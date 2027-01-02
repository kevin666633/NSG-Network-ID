package com.nsgmod.networkid;

import com.nsgmod.networkid.SignalingModels.CellRole;
import com.nsgmod.networkid.SignalingModels.ConfidenceLevel;
import com.nsgmod.networkid.SignalingModels.Direction;
import com.nsgmod.networkid.SignalingModels.EvidenceItem;
import com.nsgmod.networkid.SignalingModels.ScoreBreakdown;
import com.nsgmod.networkid.SignalingModels.VendorScore;
import com.nsgmod.networkid.VendorRules.RuleDef;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java half-point scoring and conflict resolution engine driven by {@link VendorRules}.
 * Guarantees per-rule deduplication, per-evidence-group capping, gated auxiliary rules,
 * conflict transparency, and deterministic tie ordering.
 */
public final class ScoringEngine {

    public static final class CandidateHit {
        public final String ruleId;
        public final int customHalfPoints; // <= 0 uses RuleDef.defaultHalfPoints
        public final boolean customStrong;
        public final String summary;
        public final String fieldValues;
        public final String msgType;
        public final Direction direction;
        public final long msgKey;
        public final CellRole cellRole;
        public final String bwpScope;
        public final boolean suppressed;
        public final String suppressionReason;

        public CandidateHit(String ruleId, int customHalfPoints, boolean customStrong,
                            String summary, String fieldValues, String msgType,
                            Direction direction, long msgKey, CellRole cellRole,
                            String bwpScope, boolean suppressed, String suppressionReason) {
            this.ruleId = ruleId;
            this.customHalfPoints = customHalfPoints;
            this.customStrong = customStrong;
            this.summary = summary;
            this.fieldValues = fieldValues;
            this.msgType = msgType;
            this.direction = direction;
            this.msgKey = msgKey;
            this.cellRole = cellRole;
            this.bwpScope = bwpScope;
            this.suppressed = suppressed;
            this.suppressionReason = suppressionReason;
        }
    }

    private ScoringEngine() {}

    public static ScoreBreakdown evaluate(List<CandidateHit> hits) {
        if (hits == null || hits.isEmpty()) {
            return ScoreBreakdown.empty(VendorRules.RULE_VERSION);
        }

        // Deduplicate hits by ruleId + (SCell keeps distinct sCellIndex/scope up to group cap)
        Map<String, CandidateHit> deduped = new LinkedHashMap<>();
        for (CandidateHit h : hits) {
            RuleDef def = VendorRules.get(h.ruleId);
            if (def == null) continue;
            String dedupKey = def.role == CellRole.SCELL
                    ? (h.ruleId + "@" + (h.bwpScope == null ? "-" : h.bwpScope))
                    : h.ruleId;
            CandidateHit existing = deduped.get(dedupKey);
            if (existing == null
                    || (!h.suppressed && existing.suppressed)
                    || (h.suppressed == existing.suppressed && effectiveRaw(h, def) > effectiveRaw(existing, def))) {
                deduped.put(dedupKey, h);
            }
        }

        // Partition into primary vs requiresPrimaryEvidence per vendor
        Map<String, Integer> primaryScoreByVendor = new HashMap<>();
        for (String vendor : VendorRules.VENDOR_ORDER) {
            primaryScoreByVendor.put(vendor, 0);
        }
        Map<String, Map<String, Integer>> primaryGroupTrack = new HashMap<>();
        for (CandidateHit h : deduped.values()) {
            if (h.suppressed) continue;
            RuleDef def = VendorRules.get(h.ruleId);
            if (def.requiresPrimaryEvidence) continue;
            int raw = effectiveRaw(h, def);
            if (raw <= 0) continue;
            Map<String, Integer> grpMap = primaryGroupTrack.get(def.vendor);
            if (grpMap == null) {
                grpMap = new HashMap<>();
                primaryGroupTrack.put(def.vendor, grpMap);
            }
            int used = getIntOrZero(grpMap, def.group);
            int cap = VendorRules.groupCapHalfPoints(def.group);
            int eff = Math.min(raw, Math.max(0, cap - used));
            if (eff > 0) {
                grpMap.put(def.group, used + eff);
                primaryScoreByVendor.put(def.vendor, getIntOrZero(primaryScoreByVendor, def.vendor) + eff);
            }
        }

        // Finalize items per vendor (applying group caps and gating aux rules)
        Map<String, List<EvidenceItem>> vendorItems = new LinkedHashMap<>();
        Map<String, Map<String, Integer>> vendorGroupPts = new LinkedHashMap<>();
        Map<String, Integer> vendorTotal = new LinkedHashMap<>();
        Map<String, Integer> vendorRawTotal = new LinkedHashMap<>();
        Map<String, Boolean> vendorStrong = new LinkedHashMap<>();

        for (String vendor : VendorRules.VENDOR_ORDER) {
            vendorItems.put(vendor, new ArrayList<>());
            vendorGroupPts.put(vendor, new LinkedHashMap<>());
            vendorTotal.put(vendor, 0);
            vendorRawTotal.put(vendor, 0);
            vendorStrong.put(vendor, Boolean.FALSE);
        }

        for (CandidateHit h : deduped.values()) {
            RuleDef def = VendorRules.get(h.ruleId);
            String vendor = def.vendor;
            int raw = effectiveRaw(h, def);
            int eff = 0;
            String note = h.suppressionReason;

            if (!h.suppressed && raw > 0) {
                boolean primaryOk = !def.requiresPrimaryEvidence
                        || getIntOrZero(primaryScoreByVendor, vendor) > 0;
                if (!primaryOk) {
                    note = (note != null && !note.isEmpty()) ? note : "需独立主小区证据";
                } else {
                    Map<String, Integer> grpMap = vendorGroupPts.get(vendor);
                    int used = getIntOrZero(grpMap, def.group);
                    int cap = VendorRules.groupCapHalfPoints(def.group);
                    eff = Math.min(raw, Math.max(0, cap - used));
                    if (eff > 0) {
                        grpMap.put(def.group, used + eff);
                        vendorTotal.put(vendor, vendorTotal.get(vendor) + eff);
                        if (def.isStrong || h.customStrong) {
                            vendorStrong.put(vendor, Boolean.TRUE);
                        }
                        if (eff < raw) {
                            note = "证据组(" + def.group + ")封顶";
                        }
                    } else {
                        note = "证据组(" + def.group + ")已达上限";
                    }
                }
            }
            if (!h.suppressed && raw > 0) {
                vendorRawTotal.put(vendor, vendorRawTotal.get(vendor) + raw);
            }

            EvidenceItem item = new EvidenceItem(
                    def.id, VendorRules.RULE_VERSION, vendor, def.group,
                    raw, eff, note, h.summary, h.fieldValues,
                    h.msgType, h.direction, h.msgKey,
                    h.cellRole != null ? h.cellRole : def.role, h.bwpScope);
            vendorItems.get(vendor).add(item);
        }

        List<VendorScore> candidates = new ArrayList<>();
        for (String vendor : VendorRules.VENDOR_ORDER) {
            int tot = vendorTotal.get(vendor);
            int rawTot = vendorRawTotal.get(vendor);
            List<EvidenceItem> items = vendorItems.get(vendor);
            if (tot == 0 && rawTot == 0 && items.isEmpty()) continue;
            Map<String, Integer> grpMap = vendorGroupPts.get(vendor);
            int indGroups = countIndependentPrimaryGroups(grpMap);
            candidates.add(new VendorScore(
                    vendor, tot, rawTot,
                    Boolean.TRUE.equals(vendorStrong.get(vendor)),
                    indGroups, items, grpMap));
        }

        if (candidates.isEmpty()) {
            return ScoreBreakdown.empty(VendorRules.RULE_VERSION);
        }

        // Sort descending by totalHalfPoints, breaking ties by VENDOR_ORDER
        final Map<String, Integer> orderIdx = new HashMap<>();
        for (int i = 0; i < VendorRules.VENDOR_ORDER.length; i++) {
            orderIdx.put(VendorRules.VENDOR_ORDER[i], i);
        }
        Collections.sort(candidates, (a, b) -> {
            int c = Integer.compare(b.totalHalfPoints, a.totalHalfPoints);
            if (c != 0) return c;
            int sa = a.hasStrong ? 1 : 0;
            int sb = b.hasStrong ? 1 : 0;
            if (sb != sa) return Integer.compare(sb, sa);
            Integer oa = orderIdx.get(a.vendor);
            Integer ob = orderIdx.get(b.vendor);
            return Integer.compare(oa != null ? oa : 99, ob != null ? ob : 99);
        });

        VendorScore best = candidates.get(0);
        if (best.totalHalfPoints <= 0) {
            return new ScoreBreakdown(VendorRules.RULE_VERSION, null, ConfidenceLevel.UNKNOWN,
                    null, candidates, Collections.emptyList());
        }

        VendorScore second = candidates.size() > 1 ? candidates.get(1) : null;
        int secondPts = second != null ? second.totalHalfPoints : 0;
        int lead = best.totalHalfPoints - secondPts;

        String resolvedVendor;
        ConfidenceLevel confidence;
        String conflictSummary = null;
        Set<String> winningVendors = new HashSet<>();

        boolean meetsConfirm = best.totalHalfPoints >= VendorRules.CONFIRM_MIN_HALF_POINTS
                && lead >= VendorRules.CONFIRM_MIN_LEAD_HALF_POINTS
                && (best.hasStrong || best.independentGroupCount >= 2);

        if (meetsConfirm) {
            resolvedVendor = best.vendor;
            confidence = ConfidenceLevel.CONFIRMED;
            winningVendors.add(best.vendor);
            if (secondPts >= VendorRules.CONFLICT_MIN_SCORE_HALF_POINTS) {
                conflictSummary = "存在次高竞争候选: " + second.vendor + "("
                        + EvidenceItem.formatPoints(secondPts) + "分)";
            }
        } else if (second != null
                && secondPts >= VendorRules.CONFLICT_MIN_SCORE_HALF_POINTS
                && lead < VendorRules.CONFLICT_MAX_GAP_HALF_POINTS) {
            // Close multi-vendor conflict / joint candidate (e.g. 华为/大唐, 诺基亚/华为, 诺基亚/三星)
            List<String> tied = new ArrayList<>();
            for (VendorScore vc : candidates) {
                if (vc.totalHalfPoints >= VendorRules.CONFLICT_MIN_SCORE_HALF_POINTS
                        && (best.totalHalfPoints - vc.totalHalfPoints) < VendorRules.CONFLICT_MAX_GAP_HALF_POINTS) {
                    tied.add(vc.vendor);
                    winningVendors.add(vc.vendor);
                }
            }
            resolvedVendor = String.join("/", tied);
            confidence = ConfidenceLevel.CONFLICT;
            conflictSummary = "多厂商证据接近: " + formatCandidateSummary(candidates);
        } else if (second != null && lead == 0) {
            // Exact tie below 2.0 pts (e.g. 1.0 vs 1.0 RRC seg) -> cannot distinguish
            resolvedVendor = null;
            confidence = ConfidenceLevel.CONFLICT;
            conflictSummary = "低分并列待区分: " + formatCandidateSummary(candidates);
        } else {
            resolvedVendor = "疑似" + best.vendor;
            confidence = ConfidenceLevel.SUSPECTED;
            winningVendors.add(best.vendor);
            if (second != null && secondPts > 0) {
                conflictSummary = "次高候选: " + second.vendor + "("
                        + EvidenceItem.formatPoints(secondPts) + "分)";
            } else if (best.totalHalfPoints >= VendorRules.CONFIRM_MIN_HALF_POINTS
                    && !best.hasStrong && best.independentGroupCount < 2) {
                conflictSummary = "单一证据类达到分值但缺少第二独立类别佐证";
            }
        }

        List<EvidenceItem> winning = new ArrayList<>();
        for (VendorScore vs : candidates) {
            if (!winningVendors.contains(vs.vendor)) continue;
            for (EvidenceItem item : vs.items) {
                if (item.effectiveHalfPoints > 0) {
                    winning.add(item);
                }
            }
        }

        return new ScoreBreakdown(VendorRules.RULE_VERSION, resolvedVendor, confidence,
                conflictSummary, candidates, winning);
    }

    private static int getIntOrZero(Map<String, Integer> map, String key) {
        Integer v = map.get(key);
        return v != null ? v : 0;
    }

    private static int effectiveRaw(CandidateHit h, RuleDef def) {
        return h.customHalfPoints > 0 ? h.customHalfPoints : def.defaultHalfPoints;
    }

    private static int countIndependentPrimaryGroups(Map<String, Integer> grpMap) {
        int c = 0;
        for (Map.Entry<String, Integer> e : grpMap.entrySet()) {
            if (e.getValue() > 0 && !VendorRules.GRP_SCELL_AUX.equals(e.getKey())) {
                c++;
            }
        }
        return c;
    }

    private static String formatCandidateSummary(List<VendorScore> candidates) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < candidates.size(); i++) {
            VendorScore vc = candidates.get(i);
            if (vc.totalHalfPoints <= 0) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(vc.vendor).append('=').append(EvidenceItem.formatPoints(vc.totalHalfPoints)).append("分");
        }
        return sb.toString();
    }
}
