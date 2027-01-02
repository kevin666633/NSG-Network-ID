package com.nsgmod.networkid;

import com.nsgmod.networkid.BandUtils.FreqRange;
import com.nsgmod.networkid.ScoringEngine.CandidateHit;
import com.nsgmod.networkid.SignalingModels.AttributionStatus;
import com.nsgmod.networkid.SignalingModels.BetaOffsetGroup;
import com.nsgmod.networkid.SignalingModels.BwpPdschConfig;
import com.nsgmod.networkid.SignalingModels.BwpPucchConfig;
import com.nsgmod.networkid.SignalingModels.BwpPuschConfig;
import com.nsgmod.networkid.SignalingModels.CellGroupType;
import com.nsgmod.networkid.SignalingModels.CellRole;
import com.nsgmod.networkid.SignalingModels.CellRoleEntry;
import com.nsgmod.networkid.SignalingModels.CompletenessState;
import com.nsgmod.networkid.SignalingModels.ConfidenceLevel;
import com.nsgmod.networkid.SignalingModels.Direction;
import com.nsgmod.networkid.SignalingModels.EvidenceItem;
import com.nsgmod.networkid.SignalingModels.MacConfigSlice;
import com.nsgmod.networkid.SignalingModels.NzpCsiRsEntry;
import com.nsgmod.networkid.SignalingModels.RedCapInfo;
import com.nsgmod.networkid.SignalingModels.SCellDelta;
import com.nsgmod.networkid.SignalingModels.ScoreBreakdown;
import com.nsgmod.networkid.SignalingModels.SrsResourceEntry;
import com.nsgmod.networkid.SignalingModels.TddInfo;
import com.nsgmod.networkid.SignalingModels.VendorScore;
import com.nsgmod.networkid.SignalingParser.HsrStatus;
import com.nsgmod.networkid.SignalingParser.MessageKind;
import com.nsgmod.networkid.SignalingParser.ParsedSignaling;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java correlation and identification engine for domestic mobile networks.
 *
 * <p>Provides:
 * <ul>
 *   <li>Chronological station epochs per physical (RAT, ARFCN, PCI) so reused PCIs and manual
 *       historical message views never contaminate the current serving cell.</li>
 *   <li>Strict CellGroup / BWP / SCell / config-object scoping with add/mod/release lifecycles.</li>
 *   <li>Unified {@link ScoringEngine} integration (single source of truth across banner, details,
 *       history, and sanitized export).</li>
 *   <li>Spectrum-overlapping and freshness-checked LTE MBSFN + NR 7.5kHz DSS correlation.</li>
 *   <li>Monotonic duplex state (TDD vs FDD) and bounded, TTL-aware cache isolation.</li>
 * </ul>
 */
public final class NetworkIdEngine {

    static final int MAX_CELL_ENTRIES = 64;
    static final int MAX_EPOCHS_PER_CELL = 8;
    static final int MAX_PENDING_PACKETS = 32;
    static final long DEFAULT_CACHE_TTL_MS = 30L * 60L * 1000L;
    private static final long MBSFN_KEY_WINDOW = 800L;

    public interface Clock {
        long nowMs();
    }

    private static final Pattern P_COUNTDOWN = Pattern.compile("(\\d+)s");
    private static final Pattern P_PLMN_DIGITS = Pattern.compile("(\\d{3})\\s*[-\\s/]?\\s*(\\d{2,3})");

    private static final Map<String, String> ROAMING_SHORT;
    private static final Map<String, String> ROAMING_FULL;

    static {
        Map<String, String> s = new HashMap<>();
        Map<String, String> f = new HashMap<>();
        putRoaming(s, f, "46050", "移动→电信", "中国移动→中国电信");
        putRoaming(s, f, "46051", "广电→电信", "中国广电→中国电信");
        putRoaming(s, f, "46021", "电信→移动", "中国电信→中国移动");
        putRoaming(s, f, "46022", "联通→移动", "中国联通→中国移动");
        putRoaming(s, f, "46031", "移动→联通", "中国移动→中国联通");
        putRoaming(s, f, "46032", "广电→联通", "中国广电→中国联通");
        putRoaming(s, f, "46060", "电信→广电", "中国电信→中国广电");
        putRoaming(s, f, "46061", "联通→广电", "中国联通→中国广电");
        ROAMING_SHORT = Collections.unmodifiableMap(s);
        ROAMING_FULL = Collections.unmodifiableMap(f);
    }

    private static void putRoaming(Map<String, String> shortMap, Map<String, String> fullMap,
                                   String plmn, String shortName, String fullName) {
        shortMap.put(plmn, shortName);
        fullMap.put(plmn, fullName);
    }

    /** Home operator of a PLMN: 移动 / 联通 / 电信 / 广电, or null. */
    public static String operatorOf(String plmn) {
        String n = normalizePlmn(plmn);
        switch (n) {
            case "46000": case "46002": case "46004": case "46007": case "46008": case "46013":
                return "移动";
            case "46001": case "46006": case "46009": case "46010":
                return "联通";
            case "46003": case "46005": case "46011": case "46012":
                return "电信";
            case "46015":
                return "广电";
            default:
                return null;
        }
    }

    public static String normalizePlmn(String plmn) {
        if (plmn == null) return "";
        String trimmed = plmn.trim();
        if (trimmed.isEmpty()) return "";
        Matcher m = P_PLMN_DIGITS.matcher(trimmed);
        if (m.find()) {
            return m.group(1) + m.group(2);
        }
        return "";
    }

    public static String lookupRoamingShort(String plmn) {
        String norm = normalizePlmn(plmn);
        return norm.isEmpty() ? null : ROAMING_SHORT.get(norm);
    }

    public static String lookupRoamingFull(String plmn) {
        String norm = normalizePlmn(plmn);
        return norm.isEmpty() ? null : ROAMING_FULL.get(norm);
    }

    public static final class CellContext {
        public final String plmn;
        public final Integer lteEarfcn;
        public final Integer ltePci;
        public final Integer nrArfcn;
        public final Integer nrPci;
        public final Long lteEci;
        public final String headerCellId;
        public final Integer nrServingBand;
        public final Integer nrObservedBeams;
        public final AttributionStatus attributionStatus;
        public final boolean nrPciVerified;
        public final Integer hoppingIdCandidate;

        public CellContext(String plmn, Integer lteEarfcn, Integer ltePci,
                           Integer nrArfcn, Integer nrPci) {
            this(plmn, lteEarfcn, ltePci, nrArfcn, nrPci, null, null);
        }

        public CellContext(String plmn, Integer lteEarfcn, Integer ltePci,
                           Integer nrArfcn, Integer nrPci,
                           Long lteEci, String headerCellId) {
            this(plmn, lteEarfcn, ltePci, nrArfcn, nrPci, lteEci, headerCellId,
                    null, null, AttributionStatus.EXACT,
                    BandUtils.isValidNrPci(nrPci), null);
        }

        public CellContext(String plmn, Integer lteEarfcn, Integer ltePci,
                           Integer nrArfcn, Integer nrPci,
                           Long lteEci, String headerCellId,
                           Integer nrServingBand, Integer nrObservedBeams,
                           AttributionStatus attributionStatus, boolean nrPciVerified,
                           Integer hoppingIdCandidate) {
            this.plmn = plmn;
            this.lteEarfcn = lteEarfcn;
            this.ltePci = ltePci;
            this.nrArfcn = nrArfcn;
            this.nrPci = nrPci;
            this.lteEci = lteEci;
            this.headerCellId = headerCellId;
            this.nrServingBand = nrServingBand;
            this.nrObservedBeams = nrObservedBeams;
            this.attributionStatus = attributionStatus == null ? AttributionStatus.EXACT : attributionStatus;
            this.nrPciVerified = nrPciVerified;
            this.hoppingIdCandidate = hoppingIdCandidate;
        }
    }

    public static final class ResultSnapshot {
        public final String lteVendor;
        public final String nrVendor;
        public final String tddSlot;
        public final String ssbBeams;
        public final String redCap;
        public final String dl1024Qam;
        public final String hsr;
        public final String dss;
        public final String roamingShort;
        public final String roamingFull;
        public String tddSlotDetail;
        public boolean explicitFdd;
        public String shared;       // 是/否/null
        public String scellDss;     // e.g. "SCell(252)" or null
        public boolean hasNrSib1;
        public boolean hasNrAttachSignal;
        public boolean hasNrRrcResume;
        public boolean hasNrRrcReconfig;
        public boolean hasTruncatedNrSignaling;
        public int nrReconfigCount;
        public List<String> broadcastPlmns = new ArrayList<>();
        public List<String> lteEvidence = new ArrayList<>();
        public List<String> nrEvidence = new ArrayList<>();

        // Rich 1.3.0 diagnostics, capabilities, breakdown & provenance
        public ConfidenceLevel confidenceLevel = ConfidenceLevel.UNKNOWN;
        public CompletenessState completenessState = CompletenessState.NO_SIGNAL;
        public String conflictSummary;
        public List<String> missingSignaling = new ArrayList<>();
        public String cacheSource;
        public long cacheAgeMs = -1L;
        public ScoreBreakdown nrScoreBreakdown = ScoreBreakdown.empty(VendorRules.RULE_VERSION);
        public List<CellRoleEntry> cellRoles = new ArrayList<>();
        public Integer nrServingBand;
        public String nrFreqRangeLabel;
        public Integer ssbConfiguredBeams;
        public Integer ssbObservedBeams;
        public String sulDetail;
        public String hsrDetail;
        public String tddExplanation;
        public String redCapDetail;
        public String dssDetail;
        public String dl1024QamDetail;
        public String sharingDetail;
        public String roamingDetail;
        public String registeredPlmn;
        public boolean servedFromCache;
        public String sulCapabilityNote;
        public String redCapShort;

        public ResultSnapshot(String lteVendor, String nrVendor, String tddSlot,
                              String ssbBeams, String redCap, String dl1024Qam,
                              String hsr, String dss, String roamingShort, String roamingFull) {
            this.lteVendor = lteVendor;
            this.nrVendor = nrVendor;
            this.tddSlot = tddSlot;
            this.ssbBeams = ssbBeams;
            this.redCap = redCap;
            this.dl1024Qam = dl1024Qam;
            this.hsr = hsr;
            this.dss = dss;
            this.roamingShort = roamingShort;
            this.roamingFull = roamingFull;
        }

        public boolean isEmpty(String rat) {
            String summary = formatCompactSummary(rat);
            return summary == null || summary.isEmpty();
        }

        public boolean hasSufficientNrSignaling(String rat) {
            if (isLteMode(rat)) return true;
            boolean hasDedicated = hasNrAttachSignal || hasNrRrcResume || hasNrRrcReconfig;
            if (isNrNsaMode(rat)) {
                return hasDedicated;
            }
            return hasNrSib1 && hasDedicated;
        }

        public String formatCompactSummary(String rat) {
            return formatCompactSummary(rat, false, null);
        }

        public String formatCompactSummary(String rat, boolean hideNrVendor, String nrVendorPlaceholder) {
            boolean isLteOnly = isLteMode(rat);
            boolean isNrSa = isNrSaMode(rat);
            String effectiveNrVendor = hideNrVendor
                    ? nrVendorPlaceholder
                    : (nrVendor != null ? nrVendor : nrVendorPlaceholder);

            String vendor;
            if (isLteOnly) {
                vendor = lteVendor;
            } else if (isNrSa) {
                vendor = effectiveNrVendor;
            } else if (isNrNsaMode(rat) || (lteVendor != null && effectiveNrVendor != null)) {
                if (lteVendor != null && effectiveNrVendor != null && !lteVendor.equals(effectiveNrVendor)) {
                    vendor = "LTE " + lteVendor + " / NR " + effectiveNrVendor;
                } else {
                    vendor = effectiveNrVendor != null ? effectiveNrVendor : lteVendor;
                }
            } else {
                vendor = effectiveNrVendor != null ? effectiveNrVendor : lteVendor;
            }

            List<String> parts = new ArrayList<>();
            if (vendor != null) parts.add("设备方:" + vendor);
            if (!isLteOnly && tddSlot != null) parts.add("tdd配比:" + tddSlot);
            if (shared != null) parts.add("是否共享:" + shared);
            if (!isLteOnly) {
                if (dl1024Qam != null) parts.add("1024QAM");
                if (hsr != null) {
                    parts.add("是".equals(hsr) ? "高铁专网"
                            : ("疑似".equals(hsr) ? "疑似高铁专网" : ("高铁专网:" + hsr)));
                }
                if (dss != null && scellDss != null) {
                    parts.add("是".equals(dss) ? ("DSS(主+" + scellDss + ")") : ("DSS:" + scellDss));
                } else if (dss != null) {
                    parts.add("是".equals(dss) ? "DSS"
                            : ("疑似".equals(dss) ? "疑似DSS" : ("DSS:" + dss)));
                } else if (scellDss != null) {
                    parts.add("DSS:" + scellDss);
                }
            }
            if (roamingShort != null) parts.add("异网漫游:" + roamingShort);

            if (parts.isEmpty()) return null;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.size(); i++) {
                if (i > 0) sb.append("  ");
                sb.append(parts.get(i));
            }
            return sb.toString();
        }

        public List<String> formatDetailLines(String rat) {
            return formatDetailLines(rat, false, null, null, null);
        }

        public List<String> formatDetailLines(String rat, boolean hideNrVendor,
                                              String nrVendorPlaceholder, String nrVendorDetailNote) {
            return formatDetailLines(rat, hideNrVendor, nrVendorPlaceholder, nrVendorDetailNote, null);
        }

        public List<String> formatDetailLines(String rat, boolean hideNrVendor,
                                              String nrVendorPlaceholder, String nrVendorDetailNote,
                                              String nrVendorSuffix) {
            // 1.3.0: restores the compact 1.2.4 layout. Only SSB / RedCap / SUL are added when known.
            boolean isLteOnly = isLteMode(rat);
            boolean isNrSa = isNrSaMode(rat);

            List<String> lines = new ArrayList<>();
            if (!isNrSa && lteVendor != null) {
                lines.add("4G设备商：" + lteVendor);
            }
            boolean vendorVisible = false;
            if (!isLteOnly) {
                String vendorText = null;
                if (hideNrVendor) {
                    vendorText = withCountdown(nrVendorPlaceholder, nrVendorSuffix);
                } else if (nrVendor != null) {
                    vendorVisible = true;
                    String shownVendor = (confidenceLevel == ConfidenceLevel.CONFLICT && nrVendor.contains("/"))
                            ? nrVendor.replace("/", " / ")
                            : nrVendor;
                    vendorText = nrVendorSuffix != null ? (shownVendor + nrVendorSuffix)
                            : (servedFromCache ? shownVendor + "（缓存）" : shownVendor);
                } else if (nrVendorPlaceholder != null) {
                    vendorText = withCountdown(nrVendorPlaceholder, nrVendorSuffix);
                } else if (hasNrSib1 || hasNrAttachSignal || hasNrRrcResume || hasNrRrcReconfig) {
                    vendorText = "未识别";
                }
                if (vendorText != null) {
                    lines.add("5G设备商：" + vendorText);
                    if (nrVendorDetailNote != null) lines.add(nrVendorDetailNote);
                }
                if (vendorVisible && confidenceLevel == ConfidenceLevel.CONFLICT) {
                    String cand = formatCandidateScores();
                    if (cand != null) lines.add("候选评分：" + cand);
                }
            }
            if (shared != null) lines.add("是否共享：" + shared);
            if (!broadcastPlmns.isEmpty()) {
                lines.add("广播PLMN：" + String.join("、", broadcastPlmns));
            }
            if (!isLteOnly) {
                if (tddSlot != null) {
                    lines.add("上下行配比：" + tddSlot + (tddSlotDetail != null ? (" (" + tddSlotDetail + ")") : ""));
                } else if (explicitFdd) {
                    lines.add("双工制式：FDD");
                }
                String ssb = formatSsbShort();
                if (ssb != null) lines.add("SSB波束：" + ssb);
                if (redCapShort != null) lines.add("RedCap：" + redCapShort);
                if (sulDetail != null) lines.add("SUL：" + sulDetail);
                if (dl1024Qam != null) lines.add("下行1024QAM：" + dl1024Qam);
                if (hsr != null) lines.add("高铁专网：" + hsr);
                if (dss != null && scellDss != null) {
                    lines.add("DSS：" + dss + "（辅小区 " + scellDss + "）");
                } else if (dss != null) {
                    lines.add("DSS：" + dss);
                } else if (scellDss != null) {
                    lines.add("DSS：辅小区 " + scellDss);
                }
            }
            if (roamingFull != null) {
                lines.add("异网漫游：" + roamingFull);
            }
            if (!isNrSa && lteVendor != null && !lteEvidence.isEmpty()) {
                lines.add("");
                lines.add("4G识别依据：");
                for (String ev : lteEvidence) lines.add(" · " + ev);
            }
            if (!isLteOnly && !hideNrVendor && nrVendor != null) {
                List<String> ev = formatScoredEvidence();
                if (!ev.isEmpty()) {
                    lines.add("");
                    lines.add("5G识别依据：");
                    for (String e : ev) lines.add(" · " + e);
                }
            }
            return lines;
        }

        private static String withCountdown(String placeholder, String suffix) {
            if (placeholder == null) return null;
            if (suffix != null && "采集中".equals(placeholder)) {
                Matcher m = P_COUNTDOWN.matcher(suffix);
                if (m.find()) return placeholder + "（" + m.group(1) + "s）";
            }
            return placeholder;
        }

        private String formatSsbShort() {
            if (ssbConfiguredBeams == null && ssbObservedBeams == null) return null;
            StringBuilder sb = new StringBuilder();
            if (ssbConfiguredBeams != null) sb.append(ssbConfiguredBeams).append("（广播）");
            if (ssbObservedBeams != null) {
                if (sb.length() > 0) sb.append(" / ");
                sb.append(ssbObservedBeams).append("（实测）");
            }
            return sb.toString();
        }

        private String formatCandidateScores() {
            StringBuilder sb = new StringBuilder();
            for (VendorScore vs : nrScoreBreakdown.candidates) {
                if (vs.totalHalfPoints <= 0) continue;
                if (sb.length() > 0) sb.append("，");
                sb.append(vs.vendor).append(' ').append(EvidenceItem.formatPoints(vs.totalHalfPoints)).append("分");
            }
            return sb.length() == 0 ? null : sb.toString();
        }

        /** Evidence lines with the EFFECTIVE (deduplicated, capped) points computed by the scoring engine. */
        List<String> formatScoredEvidence() {
            List<String> out = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            boolean multiVendor = false;
            Set<String> vendors = new HashSet<>();
            for (EvidenceItem item : nrScoreBreakdown.winningEvidence) {
                if (item.effectiveHalfPoints > 0) vendors.add(item.vendor);
            }
            multiVendor = vendors.size() > 1;
            for (EvidenceItem item : nrScoreBreakdown.winningEvidence) {
                if (item.effectiveHalfPoints <= 0) continue;
                String line = (multiVendor ? item.vendor + "：" : "") + item.summary
                        + "（+" + EvidenceItem.formatPoints(item.effectiveHalfPoints) + "）";
                if (seen.add(line)) out.add(line);
            }
            if (out.isEmpty()) {
                for (String ev : nrEvidence) {
                    if (seen.add(ev)) out.add(ev);
                }
            }
            return out;
        }

        /**
         * Professional diagnostics for the long-press advanced dialog. Honors the current vendor visibility:
         * while the vendor is hidden (collecting / incomplete) no vendor name or score is exposed.
         */
        public List<String> formatAdvancedLines(String rat, boolean hideNrVendor, String nrVendorPlaceholder) {
            boolean isLteOnly = isLteMode(rat);
            boolean isNrSa = isNrSaMode(rat);
            List<String> lines = new ArrayList<>();
            if (rat != null && !rat.isEmpty()) {
                lines.add("当前制式：" + rat + (nrFreqRangeLabel != null ? (" (" + nrFreqRangeLabel + ")") : ""));
            }
            if (!isNrSa && lteVendor != null) lines.add("4G设备商：" + lteVendor);
            if (!isLteOnly) {
                if (hideNrVendor) {
                    lines.add("5G设备商：" + (nrVendorPlaceholder != null ? nrVendorPlaceholder : "采集中"));
                } else if (nrVendor != null) {
                    String shown = (confidenceLevel == ConfidenceLevel.CONFLICT && nrVendor.contains("/"))
                            ? nrVendor.replace("/", " / ") : nrVendor;
                    String advVendor = (shown.startsWith("疑似") && confidenceLevel == ConfidenceLevel.SUSPECTED)
                            ? shown : (shown + "（" + confidenceLevel.label + "）");
                    lines.add("5G设备商：" + advVendor);
                    if (conflictSummary != null && !conflictSummary.isEmpty()) {
                        lines.add("候选说明：" + conflictSummary);
                    }
                } else {
                    lines.add("5G设备商：未识别");
                }
                lines.add("信令完整性：" + completenessState.label);
                if (!missingSignaling.isEmpty()) {
                    lines.add("缺失信令：" + String.join("、", missingSignaling));
                }
            }
            if (servedFromCache) {
                lines.add("结果来源：缓存（上一次驻留本小区时采集）");
            } else if (cacheSource != null && !cacheSource.isEmpty()) {
                String age = cacheAgeMs >= 0 ? ((cacheAgeMs / 1000L) + "秒前更新") : "刚刚";
                lines.add("结果来源：" + cacheSource + " (" + age + ")");
            }
            if (!isLteOnly) {
                if (ssbConfiguredBeams != null || ssbObservedBeams != null) {
                    StringBuilder ssb = new StringBuilder("SSB波束：");
                    if (ssbConfiguredBeams != null) ssb.append("广播配置 ").append(ssbConfiguredBeams).append(" 个位置");
                    if (ssbObservedBeams != null) {
                        if (ssbConfiguredBeams != null) ssb.append(" / ");
                        ssb.append("实测波束 ").append(ssbObservedBeams).append(" 个");
                    } else if (ssbConfiguredBeams != null) {
                        ssb.append("（实测波束接口未提供）");
                    }
                    lines.add(ssb.toString());
                }
                if (tddExplanation != null) lines.add("TDD说明：" + tddExplanation);
                if (redCapDetail != null) lines.add("RedCap：" + redCapDetail);
                if (sulDetail != null) lines.add("SUL(小区广播)：" + sulDetail);
                if (sulCapabilityNote != null) lines.add("SUL(能力查询)：" + sulCapabilityNote);
                if (dl1024QamDetail != null) lines.add("下行1024QAM：" + dl1024QamDetail);
                if (hsr != null) lines.add("高铁专网：" + hsr + (hsrDetail != null ? (" (" + hsrDetail + ")") : ""));
                if (dssDetail != null) lines.add("DSS状态：" + dssDetail);
            }
            if (shared != null && sharingDetail != null) lines.add("共享说明：" + sharingDetail);
            if (roamingDetail != null) lines.add("漫游详情：" + roamingDetail);

            if (!cellRoles.isEmpty()) {
                lines.add("");
                lines.add("主辅小区角色：");
                for (CellRoleEntry entry : cellRoles) {
                    StringBuilder sb = new StringBuilder(" · ");
                    sb.append(formatRoleTitle(entry));
                    if (entry.arfcn != null) sb.append(" 频点 ").append(entry.arfcn);
                    if (entry.pci != null) sb.append(" PCI ").append(entry.pci);
                    boolean nrRole = entry.role != CellRole.LTE_PCELL;
                    if (nrRole && hideNrVendor) sb.append(" | 采集中");
                    else if (entry.vendor != null) sb.append(" | ").append(entry.vendor);
                    else sb.append(" | 未知");
                    if (entry.dssState != null) sb.append(" | DSS:").append(entry.dssState);
                    lines.add(sb.toString());
                }
            }
            if (!isLteOnly) {
                lines.add("");
                if (hideNrVendor) {
                    lines.add("详细评分：当前处于" + (nrVendorPlaceholder != null ? nrVendorPlaceholder : "采集中")
                            + "状态，采集完成后显示。");
                } else {
                    lines.add("详细评分：");
                    lines.addAll(formatDetailedScoreLines());
                }
            }
            return lines;
        }

        public List<String> formatDetailedScoreLines() {
            List<String> lines = new ArrayList<>();
            lines.add("规则版本：" + nrScoreBreakdown.ruleVersion);
            if (nrScoreBreakdown.candidates.isEmpty()) {
                lines.add("暂无候选厂商评分记录。");
                return lines;
            }
            VendorScore top = nrScoreBreakdown.candidates.get(0);
            VendorScore second = nrScoreBreakdown.candidates.size() > 1 ? nrScoreBreakdown.candidates.get(1) : null;
            int lead = top.totalHalfPoints - (second != null ? second.totalHalfPoints : 0);
            lines.add("判定阈值：确认需>=5分、领先>=3分且具强特征或>=2类独立证据；当前领先分差 "
                    + EvidenceItem.formatPoints(lead) + " 分");
            if (nrScoreBreakdown.conflictSummary != null) {
                lines.add("冲突摘要：" + nrScoreBreakdown.conflictSummary);
            }
            for (VendorScore vs : nrScoreBreakdown.candidates) {
                lines.add("");
                lines.add("■ " + vs.vendor + "：有效 " + EvidenceItem.formatPoints(vs.totalHalfPoints)
                        + " 分（原始 " + EvidenceItem.formatPoints(vs.rawHalfPoints)
                        + " 分，独立证据类 " + vs.independentGroupCount
                        + (vs.hasStrong ? "，含强组合" : "") + "）");
                for (EvidenceItem item : vs.items) {
                    lines.add("   - " + item.formatDetailedAuditLine());
                }
            }
            return lines;
        }

        private static String formatRoleTitle(CellRoleEntry entry) {
            switch (entry.role) {
                case LTE_PCELL: return "LTE锚点/PCell";
                case PCELL: return "NR PCell";
                case PSCELL: return "NR PSCell";
                case SCELL:
                    return entry.sCellIndex != null ? ("SCell#" + entry.sCellIndex) : "SCell";
                default: return "未知小区";
            }
        }
    }

    static boolean isLteMode(String rat) {
        return rat != null && rat.equalsIgnoreCase("LTE");
    }

    static boolean isNrSaMode(String rat) {
        return rat != null && (rat.equalsIgnoreCase("NR-SA") || rat.equalsIgnoreCase("NR5G"));
    }

    static boolean isNrNsaMode(String rat) {
        return rat != null && (rat.equalsIgnoreCase("NR-NSA") || rat.equalsIgnoreCase("EN-DC"));
    }

    // -----------------------------------------------------------------------
    // Per-BWP, Per-MAC, Per-SCell, Per-NZP, and Monotonic StationEpoch state
    // -----------------------------------------------------------------------

    private static final class BwpState {
        final CellGroupType group;
        final int bwpId;
        final boolean initialBwp;

        Integer[] deltaF;
        long deltaFMsgKey = -1L;
        String deltaFMsgType = "未知";
        Direction deltaFDirection = Direction.UNKNOWN;

        final Map<Integer, Set<Integer>> pucchSets = new LinkedHashMap<>();
        final Map<Integer, Long> pucchSetKeys = new LinkedHashMap<>();
        String pucchSetsMsgType = "未知";
        Direction pucchSetsDir = Direction.UNKNOWN;
        long pucchSetsMsgKey = -1L;

        final Set<Integer> srResources = new LinkedHashSet<>();
        String srMsgType = "未知";
        Direction srDir = Direction.UNKNOWN;
        long srMsgKey = -1L;

        final Set<String> alphas = new LinkedHashSet<>();
        String alphaMsgType = "未知";
        Direction alphaDir = Direction.UNKNOWN;
        long alphaMsgKey = -1L;

        Boolean tpcDisabled;
        String tpcMsgType = "未知";
        Direction tpcDir = Direction.UNKNOWN;
        long tpcMsgKey = -1L;

        final List<BetaOffsetGroup> betaGroups = new ArrayList<>();
        long betaMsgKey = -1L;

        boolean hasDmrsType2Len2;
        String dmrsMsgType = "未知";
        Direction dmrsDir = Direction.UNKNOWN;
        long dmrsMsgKey = -1L;

        boolean dl1024Qam;
        final Set<Integer> zpCsiRsActiveIds = new LinkedHashSet<>();
        final Map<Integer, Boolean> zpActiveById = new LinkedHashMap<>();
        final Map<Integer, Long> zpKeyById = new LinkedHashMap<>();
        String zpMsgType = "未知";
        Direction zpDir = Direction.UNKNOWN;
        long zpMsgKey = -1L;

        final Set<Integer> pdcchScramblingIds = new LinkedHashSet<>();
        String pdcchMsgType = "未知";
        Direction pdcchDir = Direction.UNKNOWN;
        long pdcchMsgKey = -1L;

        BwpState(CellGroupType group, int bwpId, boolean initialBwp) {
            this.group = group;
            this.bwpId = bwpId;
            this.initialBwp = initialBwp;
        }

        String scopeLabel() {
            return group.name() + (initialBwp ? ":initial" : (":bwp" + bwpId));
        }

        void applyZpChange(int id, boolean active, long key) {
            Long prev = zpKeyById.get(id);
            if (key < 0 || prev == null || key >= prev) {
                zpActiveById.put(id, active);
                if (key >= 0) zpKeyById.put(id, key);
                if (active) zpCsiRsActiveIds.add(id);
                else zpCsiRsActiveIds.remove(id);
            }
        }
    }

    private static final class MacState {
        final CellGroupType group;
        String srProhibitTimer;
        long srKey = -1L;
        String retxBsrTimer;
        long bsrKey = -1L;
        String phrPeriodicTimer;
        long phrPerKey = -1L;
        String phrProhibitTimer;
        long phrProhKey = -1L;
        String phrTxPowerFactorChange;
        long phrPwrKey = -1L;
        String phrModeOtherCg;
        long phrModeKey = -1L;
        String msgType = "未知";
        Direction direction = Direction.UNKNOWN;
        long msgKey = -1L;

        MacState(CellGroupType group) {
            this.group = group;
        }

        void merge(MacConfigSlice slice, long key) {
            if (slice.srProhibitTimer != null && (key < 0 || key >= srKey)) {
                this.srProhibitTimer = slice.srProhibitTimer;
                if (key >= 0) this.srKey = key;
            }
            if (slice.retxBsrTimer != null && (key < 0 || key >= bsrKey)) {
                this.retxBsrTimer = slice.retxBsrTimer;
                if (key >= 0) this.bsrKey = key;
            }
            if (slice.phrPeriodicTimer != null && (key < 0 || key >= phrPerKey)) {
                this.phrPeriodicTimer = slice.phrPeriodicTimer;
                if (key >= 0) this.phrPerKey = key;
            }
            if (slice.phrProhibitTimer != null && (key < 0 || key >= phrProhKey)) {
                this.phrProhibitTimer = slice.phrProhibitTimer;
                if (key >= 0) this.phrProhKey = key;
            }
            if (slice.phrTxPowerFactorChange != null && (key < 0 || key >= phrPwrKey)) {
                this.phrTxPowerFactorChange = slice.phrTxPowerFactorChange;
                if (key >= 0) this.phrPwrKey = key;
            }
            if (slice.phrModeOtherCg != null && (key < 0 || key >= phrModeKey)) {
                this.phrModeOtherCg = slice.phrModeOtherCg;
                if (key >= 0) this.phrModeKey = key;
            }
            if (key < 0 || key >= this.msgKey) {
                this.msgKey = key;
                this.msgType = slice.sourceMsgType;
                this.direction = slice.sourceDirection;
            }
        }
    }

    private static final class SrsState {
        SrsResourceEntry entry;
        long msgKey = -1L;

        SrsState(SrsResourceEntry entry, long msgKey) {
            this.entry = entry;
            this.msgKey = msgKey;
        }
    }

    private static final class NzpState {
        final int resourceId;
        Integer scramblingId;
        boolean active;
        long lastMsgKey = -1L;
        String msgType = "未知";
        Direction direction = Direction.UNKNOWN;

        NzpState(int resourceId) {
            this.resourceId = resourceId;
        }
    }

    private static final class SCellState {
        final CellGroupType group;
        final int sCellIndex;
        boolean active;
        long lastConfigMsgKey = -1L;
        long lastReleaseMsgKey = -1L;
        long lastCrsMsgKey = -1L;
        Integer physCellId;
        Integer ssbArfcn;
        boolean lteCrsActive;
        final Set<Integer> pdcchScramblingIds = new LinkedHashSet<>();
        boolean dl1024Qam;
        String tddSlotPattern;
        boolean hasPuschAlpha1;
        boolean hasPuschAlpha07;

        SCellState(CellGroupType group, int sCellIndex) {
            this.group = group;
            this.sCellIndex = sCellIndex;
        }

        void apply(SCellDelta delta, long key) {
            if (delta.release) {
                if (key < 0 || key >= lastReleaseMsgKey) {
                    lastReleaseMsgKey = key;
                }
                if (lastConfigMsgKey < 0 || lastReleaseMsgKey > lastConfigMsgKey || (key < 0)) {
                    clearFields();
                    active = false;
                }
                return;
            }

            if (key >= 0 && lastReleaseMsgKey >= 0 && key < lastReleaseMsgKey) {
                return; // stale add/modify older than explicit release
            }
            if (delta.physCellId != null && this.physCellId != null && !this.physCellId.equals(delta.physCellId)) {
                if (key >= 0 && lastConfigMsgKey >= 0 && key < lastConfigMsgKey) {
                    return; // stale previous-PCI config on same index
                }
                clearFields(); // same index reused for a different PCI -> wipe old PCI's state!
            }
            active = true;
            if (key >= 0 && key > lastConfigMsgKey) {
                lastConfigMsgKey = key;
            }
            if (delta.physCellId != null) this.physCellId = delta.physCellId;
            if (delta.ssbArfcn != null) this.ssbArfcn = delta.ssbArfcn;
            if (delta.lteCrsSetup != null && (key < 0 || key >= lastCrsMsgKey)) {
                this.lteCrsActive = Boolean.TRUE.equals(delta.lteCrsSetup);
                if (key >= 0) this.lastCrsMsgKey = key;
            }
            if (!delta.pdcchScramblingIds.isEmpty()) this.pdcchScramblingIds.addAll(delta.pdcchScramblingIds);
            if (delta.dl1024Qam) this.dl1024Qam = true;
            if (delta.tddSlotPattern != null) this.tddSlotPattern = delta.tddSlotPattern;
            if (delta.hasPuschAlpha1) this.hasPuschAlpha1 = true;
            if (delta.hasPuschAlpha07) this.hasPuschAlpha07 = true;
        }

        void forceRelease(long key) {
            if (key < 0 || key >= lastReleaseMsgKey) {
                lastReleaseMsgKey = key;
            }
            if (lastConfigMsgKey < 0 || lastReleaseMsgKey >= lastConfigMsgKey || key < 0) {
                clearFields();
                active = false;
            }
        }

        private void clearFields() {
            physCellId = null;
            ssbArfcn = null;
            lteCrsActive = false;
            pdcchScramblingIds.clear();
            dl1024Qam = false;
            tddSlotPattern = null;
            hasPuschAlpha1 = false;
            hasPuschAlpha07 = false;
        }
    }

    private static final class CapFact {
        final long msgKey;
        final String bands;
        final Set<Integer> bandSet;

        CapFact(long msgKey, Set<Integer> bandSet) {
            this.msgKey = msgKey;
            this.bandSet = new LinkedHashSet<>(bandSet);
            this.bands = formatBandSet(this.bandSet);
        }

        /** Keeps the newest independent message that satisfied the combination. */
        static CapFact keep(CapFact old, long msgKey, Set<Integer> bandSet) {
            if (old == null || msgKey < 0 || msgKey >= old.msgKey) return new CapFact(msgKey, bandSet);
            return old;
        }
    }

    private static final class StationEpoch {
        String cellId;
        long startKey = -1L;
        long lastCellIdMsgKey = -1L;
        long createdAtMs;
        long updatedAtMs;
        String ruleVersion = VendorRules.RULE_VERSION;

        long lastPlmnMsgKey = -1L;
        long lastDuplexMsgKey = -1L;
        long lastSib1ConfigMsgKey = -1L;
        long lastLteVendorMsgKey = -1L;
        long lastPrimaryCrsMsgKey = -1L;
        long lastScgMsgKey = -1L;

        // LTE fields
        String lteVendor;
        List<String> plmns = new ArrayList<>();
        int[] lteDeltaF;

        // NR identity & SIB1/Cap fields
        List<String> nrPlmns = new ArrayList<>();
        Integer nrArfcn;
        Integer nrPci;
        boolean nrPciVerified;
        Integer nrServingBand;
        Integer nrObservedBeams;

        Integer p0Nominal;
        Integer p0NominalWithGrant;
        Integer msg1FrequencyStart;
        boolean hasSib1Sul;
        Integer sib1SulBand;
        boolean hasRanac;
        boolean imsEmergencySupport;
        boolean useFullResumeId;
        long sib1MsgKey = -1L;

        // Aggregated capability-enquiry facts: used ONLY as conservative negative gates/display.
        final Set<Integer> requestedNrBands = new LinkedHashSet<>();
        boolean hasMaxCarriersRequested;
        boolean hasSulBandRequest;
        boolean hasEricssonMfbi;
        boolean hasNokiaBandHint;
        boolean hasZteBandHint;
        boolean hasOmitEnDc;
        boolean hasRrcSegAllowed;
        long capMsgKey = -1L;
        long omitEnDcKey = -1L;
        long rrcSegKey = -1L;

        // 1.3.0: positive combination facts that MUST hold inside one single capability enquiry.
        CapFact capHwMaxCarrierSul;
        CapFact capEricssonMfbi;
        CapFact capZteN95N98Only;
        CapFact capZteBands;
        CapFact capNokiaBands;
        CapFact capDtMaxCarrierNoSul;
        final List<CapFact> capBandChunks = new ArrayList<>();

        // 1.3.0: separate freshness for broadcast (SIB1/SIB2) and dedicated (RRC/Cap) evidence.
        long lastBroadcastAtMs = -1L;
        long lastDedicatedAtMs = -1L;
        long lastIngestKey = -1L;
        boolean sib1CompleteSeen;
        HsrStatus hsrSib1Status = HsrStatus.NONE;
        HsrStatus hsrDedStatus = HsrStatus.NONE;
        String hsrSib1Detail;
        String hsrDedDetail;
        boolean freqShiftSib1;
        boolean freqShiftDed;

        // Scoped dedicated state
        final Map<String, BwpState> bwpStates = new LinkedHashMap<>();
        final Map<CellGroupType, MacState> macStates = new LinkedHashMap<>();
        final Map<Integer, NzpState> nzpStates = new LinkedHashMap<>();
        final Map<String, SrsState> srsStates = new LinkedHashMap<>();
        final Map<String, SCellState> scells = new LinkedHashMap<>();

        boolean hasCsiAperiodicNoTimeRestr;
        boolean hasCsiNonAperiodic;
        long aperiodicCsiKey = -1L;
        String aperiodicCsiMsgType = "未知";

        boolean rrcSetupHasDirectRlfTimers;
        boolean rrcSetupMissingPucchPowerControl;
        boolean scgActive;
        Integer scgSpCellServCellIndex;
        long scgServCellMsgKey = -1L;
        String scgServCellMsgType = "未知";

        boolean hasNrSib1;
        boolean hasNrRrcSetup;
        boolean hasNrRrcResume;
        boolean hasNrUeCapEnquiry;
        boolean hasNrRrcReconfig;
        final Set<Long> truncatedNrKeys = new LinkedHashSet<>();
        final Set<Long> mergedNrReconfigKeys = new HashSet<>();
        int mergedNrReconfigUnkeyedCount;

        // Features
        HsrStatus hsrStatus = HsrStatus.NONE;
        boolean hsrUnrestricted;
        String hsrDetail;
        String tddSlotPattern;
        String tddSlotDetail;
        String tddExplanation;
        boolean explicitFdd;
        String redCapStatus;
        RedCapInfo redCapInfo;
        Integer ssbBeamCount;
        boolean nrFreqShift7p5;
        long nrFreqShiftMsgKey = -1L;
        boolean nrLteCrsRateMatch;
        boolean dl1024Qam;
        String dl1024QamBwp;

        StationEpoch(String cellId, long startKey, long nowMs) {
            this.cellId = cellId;
            this.startKey = startKey;
            this.lastCellIdMsgKey = (cellId != null && startKey >= 0) ? startKey : -1L;
            this.createdAtMs = nowMs;
            this.updatedAtMs = nowMs;
        }

        void touch(long nowMs) {
            this.updatedAtMs = nowMs;
        }

        boolean broadcastStale(long nowMs, long ttlMs) {
            return ttlMs > 0 && lastBroadcastAtMs >= 0 && nowMs - lastBroadcastAtMs > ttlMs;
        }

        /** Re-visit of a known cell after another station: SCell configuration of the old connection ends. */
        void startNewVisit() {
            for (SCellState sc : scells.values()) {
                sc.forceRelease(-1L);
            }
        }

        boolean dedicatedStale(long nowMs, long ttlMs) {
            return ttlMs > 0 && lastDedicatedAtMs >= 0 && nowMs - lastDedicatedAtMs > ttlMs;
        }

        /** Drops expired broadcast/dedicated evidence BEFORE new data is merged, so it cannot be revived. */
        void expireStaleParts(long nowMs, long ttlMs) {
            if (broadcastStale(nowMs, ttlMs)) {
                resetBroadcast();
                lastBroadcastAtMs = -1L;
            }
            if (dedicatedStale(nowMs, ttlMs)) {
                resetDedicated();
                lastDedicatedAtMs = -1L;
            }
        }

        void resetBroadcast() {
            plmns = new ArrayList<>();
            nrPlmns = new ArrayList<>();
            lteVendor = null;
            lteDeltaF = null;
            p0Nominal = null;
            p0NominalWithGrant = null;
            msg1FrequencyStart = null;
            hasSib1Sul = false;
            sib1SulBand = null;
            hasRanac = false;
            imsEmergencySupport = false;
            useFullResumeId = false;
            sib1MsgKey = -1L;
            lastSib1ConfigMsgKey = -1L;
            lastPlmnMsgKey = -1L;
            lastLteVendorMsgKey = -1L;
            lastDuplexMsgKey = -1L;
            hasNrSib1 = false;
            sib1CompleteSeen = false;
            hsrSib1Status = HsrStatus.NONE;
            hsrSib1Detail = null;
            freqShiftSib1 = false;
            hsrUnrestricted = false;
            tddSlotPattern = null;
            tddSlotDetail = null;
            tddExplanation = null;
            explicitFdd = false;
            redCapStatus = null;
            redCapInfo = null;
            ssbBeamCount = null;
            recomputeCombined();
        }

        void resetDedicated() {
            requestedNrBands.clear();
            hasMaxCarriersRequested = false;
            hasSulBandRequest = false;
            hasEricssonMfbi = false;
            hasNokiaBandHint = false;
            hasZteBandHint = false;
            hasOmitEnDc = false;
            hasRrcSegAllowed = false;
            capMsgKey = -1L;
            omitEnDcKey = -1L;
            rrcSegKey = -1L;
            capHwMaxCarrierSul = null;
            capEricssonMfbi = null;
            capZteN95N98Only = null;
            capZteBands = null;
            capNokiaBands = null;
            capDtMaxCarrierNoSul = null;
            capBandChunks.clear();
            bwpStates.clear();
            macStates.clear();
            nzpStates.clear();
            srsStates.clear();
            scells.clear();
            hasCsiAperiodicNoTimeRestr = false;
            hasCsiNonAperiodic = false;
            aperiodicCsiKey = -1L;
            rrcSetupHasDirectRlfTimers = false;
            rrcSetupMissingPucchPowerControl = false;
            scgActive = false;
            scgSpCellServCellIndex = null;
            scgServCellMsgKey = -1L;
            lastScgMsgKey = -1L;
            hasNrRrcSetup = false;
            hasNrRrcResume = false;
            hasNrUeCapEnquiry = false;
            hasNrRrcReconfig = false;
            truncatedNrKeys.clear();
            mergedNrReconfigKeys.clear();
            mergedNrReconfigUnkeyedCount = 0;
            hsrDedStatus = HsrStatus.NONE;
            hsrDedDetail = null;
            freqShiftDed = false;
            nrLteCrsRateMatch = false;
            lastPrimaryCrsMsgKey = -1L;
            dl1024Qam = false;
            dl1024QamBwp = null;
            recomputeCombined();
        }

        void recomputeCombined() {
            if (hsrSib1Status == HsrStatus.CONFIRMED || hsrDedStatus == HsrStatus.CONFIRMED) {
                hsrStatus = HsrStatus.CONFIRMED;
                hsrDetail = hsrDedStatus == HsrStatus.CONFIRMED && hsrDedDetail != null
                        ? hsrDedDetail : hsrSib1Detail;
            } else if (hsrSib1Status == HsrStatus.CANDIDATE || hsrDedStatus == HsrStatus.CANDIDATE) {
                hsrStatus = HsrStatus.CANDIDATE;
                hsrDetail = hsrDedDetail != null ? hsrDedDetail : hsrSib1Detail;
            } else {
                hsrStatus = HsrStatus.NONE;
                hsrDetail = null;
            }
            nrFreqShift7p5 = freqShiftSib1 || freqShiftDed;
        }

        void mergeLte(ParsedSignaling p, long msgKey, long nowMs) {
            touch(nowMs);
            lastBroadcastAtMs = nowMs;
            if (msgKey > lastIngestKey) lastIngestKey = msgKey;
            if (!p.sib1Plmns.isEmpty() && (msgKey < 0 || msgKey >= lastPlmnMsgKey || plmns.isEmpty())) {
                plmns = new ArrayList<>(p.sib1Plmns);
                if (msgKey >= 0) lastPlmnMsgKey = msgKey;
            }
            if (p.lteVendor != null && (msgKey < 0 || msgKey >= lastLteVendorMsgKey || lteVendor == null)) {
                lteVendor = p.lteVendor;
                lteDeltaF = p.lteDeltaFPucch;
                if (msgKey >= 0) lastLteVendorMsgKey = msgKey;
            }
        }

        void mergeNr(ParsedSignaling p, CellContext ctx, long msgKey, long nowMs) {
            touch(nowMs);
            boolean broadcastOnly = p.isNrSib1 && !p.isNrRrcReconfig && !p.isNrRrcSetup
                    && !p.isNrRrcResume && !p.isNrUeCapEnquiry;
            boolean hasBroadcastContent = p.isNrSib1 || p.p0Nominal != null || p.p0NominalWithGrant != null
                    || p.msg1FrequencyStart != null || p.hasSib1Sul || p.hasRanac
                    || p.imsEmergencySupport || p.useFullResumeId || p.tddSlotPattern != null
                    || p.explicitFdd || p.redCapStatus != null || p.ssbBeamCount != null;
            boolean hasDedicatedContent = p.isNrRrcReconfig || p.isNrRrcSetup || p.isNrRrcResume
                    || p.isNrUeCapEnquiry || !p.bwpPucchConfigs.isEmpty() || !p.bwpPuschConfigs.isEmpty()
                    || !p.bwpPdschConfigs.isEmpty() || !p.macConfigs.isEmpty() || !p.srsResources.isEmpty()
                    || !p.nzpCsiRsEntries.isEmpty() || !p.scellDeltas.isEmpty()
                    || p.primaryLteCrsSetup || p.primaryLteCrsRelease
                    || p.scgSpCellServCellIndex != null || p.scgReleased || p.dl1024Qam
                    || !p.requestedNrBands.isEmpty() || p.hasMaxCarriersRequested
                    || p.hasOmitEnDc || p.hasRrcSegAllowed;
            if (hasBroadcastContent) lastBroadcastAtMs = nowMs;
            if (hasDedicatedContent) lastDedicatedAtMs = nowMs;
            if (msgKey > lastIngestKey) lastIngestKey = msgKey;
            if (msgKey >= 0) {
                truncatedNrKeys.remove(msgKey);
            }
            if (ctx != null) {
                if (BandUtils.isValidNrArfcn(ctx.nrArfcn)) nrArfcn = ctx.nrArfcn;
                if (BandUtils.isValidNrPci(ctx.nrPci)) {
                    nrPci = ctx.nrPci;
                    nrPciVerified |= ctx.nrPciVerified;
                }
                if (ctx.nrServingBand != null && ctx.nrServingBand > 0) {
                    nrServingBand = ctx.nrServingBand;
                }
                if (ctx.nrObservedBeams != null && ctx.nrObservedBeams > 0) {
                    nrObservedBeams = ctx.nrObservedBeams;
                }
            }
            if (BandUtils.isValidNrPci(p.targetNrPci)) {
                nrPci = p.targetNrPci;
                nrPciVerified = true;
            } else if (BandUtils.isValidNrPci(p.packetPci) && nrPci == null) {
                nrPci = p.packetPci;
                nrPciVerified = true;
            }

            if (!p.sib1Plmns.isEmpty() && (msgKey < 0 || msgKey >= lastPlmnMsgKey || nrPlmns.isEmpty())) {
                nrPlmns = new ArrayList<>(p.sib1Plmns);
                if (msgKey >= 0) lastPlmnMsgKey = msgKey;
            }

            boolean allowSib1Update = (msgKey < 0 || msgKey >= lastSib1ConfigMsgKey);
            boolean blockedByNewerCompleteSib1 = sib1CompleteSeen && !allowSib1Update;
            if (p.sib1Complete && allowSib1Update) {
                // A complete, newer SIB1 replaces the whole broadcast configuration: fields that are
                // absent in the new SIB1 are revoked (e.g. SUL removed), never kept from older SIB1s.
                p0Nominal = p.p0Nominal;
                p0NominalWithGrant = p.p0NominalWithGrant;
                msg1FrequencyStart = p.msg1FrequencyStart;
                hasSib1Sul = p.hasSib1Sul;
                sib1SulBand = p.sib1SulBand;
                hasRanac = p.hasRanac;
                imsEmergencySupport = p.imsEmergencySupport;
                useFullResumeId = p.useFullResumeId;
                redCapStatus = p.redCapStatus;
                redCapInfo = p.redCapInfo;
                ssbBeamCount = p.ssbBeamCount;
                hsrSib1Status = p.hsrStatus;
                hsrSib1Detail = p.hsrEvidenceDetail;
                hsrUnrestricted = p.hsrUnrestricted;
                freqShiftSib1 = p.nrFreqShift7p5;
                if (p.nrFreqShift7p5 && msgKey >= 0) nrFreqShiftMsgKey = Math.max(nrFreqShiftMsgKey, msgKey);
                sib1CompleteSeen = true;
            } else if (!blockedByNewerCompleteSib1) {
                // Partial / non-SIB1 containers can only ADD information; they never revoke or
                // resurrect fields already superseded by a newer complete SIB1.
                if (p.p0Nominal != null && (allowSib1Update || p0Nominal == null)) p0Nominal = p.p0Nominal;
                if (p.p0NominalWithGrant != null && (allowSib1Update || p0NominalWithGrant == null)) {
                    p0NominalWithGrant = p.p0NominalWithGrant;
                }
                if (p.msg1FrequencyStart != null && (allowSib1Update || msg1FrequencyStart == null)) {
                    msg1FrequencyStart = p.msg1FrequencyStart;
                }
                if (p.hasSib1Sul) {
                    hasSib1Sul = true;
                    if (p.sib1SulBand != null) sib1SulBand = p.sib1SulBand;
                }
                if (p.hasRanac) hasRanac = true;
                if (p.imsEmergencySupport) imsEmergencySupport = true;
                if (p.useFullResumeId) useFullResumeId = true;
            }
            if (msgKey >= 0 && (p.isNrSib1 || p.p0Nominal != null || p.p0NominalWithGrant != null || p.msg1FrequencyStart != null)) {
                if (allowSib1Update) lastSib1ConfigMsgKey = msgKey;
                sib1MsgKey = Math.max(sib1MsgKey, msgKey);
            }

            if (!p.requestedNrBands.isEmpty()) {
                requestedNrBands.addAll(p.requestedNrBands);
                for (Integer band : p.requestedNrBands) {
                    if (band != null) {
                        if (SignalingParser.isSulBand(band)) hasSulBandRequest = true;
                        if (band >= 257) hasZteBandHint = true;
                    }
                }
            }
            if (p.hasMaxCarriersRequested) hasMaxCarriersRequested = true;
            if (p.hasSulBandRequest) hasSulBandRequest = true;
            if (p.hasEricssonMfbi) hasEricssonMfbi = true;
            if (p.hasNokiaBandHint) hasNokiaBandHint = true;
            if (p.hasZteBandHint) hasZteBandHint = true;
            if (p.hasOmitEnDc) {
                hasOmitEnDc = true;
                if (msgKey >= 0) omitEnDcKey = Math.max(omitEnDcKey, msgKey);
            }
            if (p.hasRrcSegAllowed) {
                hasRrcSegAllowed = true;
                if (msgKey >= 0) rrcSegKey = Math.max(rrcSegKey, msgKey);
            }
            if (p.isNrUeCapEnquiry && msgKey >= 0) capMsgKey = Math.max(capMsgKey, msgKey);
            if (p.isNrUeCapEnquiry || !p.requestedNrBands.isEmpty() || p.hasMaxCarriersRequested) {
                mergeCapabilityFacts(p, msgKey);
            }

            // Merge Scoped PUCCH BWPs
            for (BwpPucchConfig pucch : p.bwpPucchConfigs) {
                BwpState bwp = getOrCreateBwp(pucch.group, pucch.bwpId, pucch.initialBwp);
                if (pucch.hasPucchPowerControl && (msgKey < 0 || msgKey >= bwp.deltaFMsgKey)) {
                    bwp.deltaF = pucch.deltaF != null ? pucch.deltaF.clone() : null;
                    bwp.deltaFMsgKey = msgKey;
                    bwp.deltaFMsgType = pucch.sourceMsgType;
                    bwp.deltaFDirection = pucch.sourceDirection;
                }
                if (!pucch.resourceSets.isEmpty()) {
                    for (Map.Entry<Integer, Set<Integer>> e : pucch.resourceSets.entrySet()) {
                        Long prevSetKey = bwp.pucchSetKeys.get(e.getKey());
                        if (msgKey < 0 || prevSetKey == null || msgKey >= prevSetKey) {
                            bwp.pucchSets.put(e.getKey(), new LinkedHashSet<>(e.getValue()));
                            if (msgKey >= 0) bwp.pucchSetKeys.put(e.getKey(), msgKey);
                        }
                    }
                    if (msgKey < 0 || msgKey >= bwp.pucchSetsMsgKey) {
                        bwp.pucchSetsMsgType = pucch.sourceMsgType;
                        bwp.pucchSetsDir = pucch.sourceDirection;
                        if (msgKey >= 0) bwp.pucchSetsMsgKey = msgKey;
                    }
                }
                if (!pucch.srResources.isEmpty()) {
                    bwp.srResources.addAll(pucch.srResources);
                    if (msgKey < 0 || msgKey >= bwp.srMsgKey) {
                        bwp.srMsgType = pucch.sourceMsgType;
                        bwp.srDir = pucch.sourceDirection;
                        if (msgKey >= 0) bwp.srMsgKey = msgKey;
                    }
                }
            }

            // Merge Scoped PUSCH BWPs
            for (BwpPuschConfig pusch : p.bwpPuschConfigs) {
                BwpState bwp = getOrCreateBwp(pusch.group, pusch.bwpId, pusch.initialBwp);
                if (!pusch.alphas.isEmpty()) {
                    bwp.alphas.addAll(pusch.alphas);
                    if (msgKey < 0 || msgKey >= bwp.alphaMsgKey) {
                        bwp.alphaMsgType = pusch.sourceMsgType;
                        bwp.alphaDir = pusch.sourceDirection;
                        if (msgKey >= 0) bwp.alphaMsgKey = msgKey;
                    }
                }
                if (pusch.tpcAccumulationDisabled != null && (msgKey < 0 || msgKey >= bwp.tpcMsgKey)) {
                    bwp.tpcDisabled = pusch.tpcAccumulationDisabled;
                    bwp.tpcMsgType = pusch.sourceMsgType;
                    bwp.tpcDir = pusch.sourceDirection;
                    if (msgKey >= 0) bwp.tpcMsgKey = msgKey;
                }
                if (!pusch.betaGroups.isEmpty() && (msgKey < 0 || msgKey >= bwp.betaMsgKey)) {
                    bwp.betaGroups.clear();
                    for (BetaOffsetGroup bg : pusch.betaGroups) bwp.betaGroups.add(bg.copy());
                    if (msgKey >= 0) bwp.betaMsgKey = msgKey;
                }
            }

            // Merge Scoped PDSCH / PDCCH BWPs
            for (BwpPdschConfig pdsch : p.bwpPdschConfigs) {
                BwpState bwp = getOrCreateBwp(pdsch.group, pdsch.bwpId, pdsch.initialBwp);
                if (pdsch.hasDmrsType2Len2) {
                    bwp.hasDmrsType2Len2 = true;
                    if (msgKey < 0 || msgKey >= bwp.dmrsMsgKey) {
                        bwp.dmrsMsgType = pdsch.sourceMsgType;
                        bwp.dmrsDir = pdsch.sourceDirection;
                        if (msgKey >= 0) bwp.dmrsMsgKey = msgKey;
                    }
                }
                if (pdsch.dl1024Qam) {
                    bwp.dl1024Qam = true;
                    dl1024Qam = true;
                    dl1024QamBwp = bwp.scopeLabel();
                }
                if (!pdsch.zpCsiRsAddIds.isEmpty()) {
                    for (Integer id : pdsch.zpCsiRsAddIds) {
                        if (id != null) bwp.applyZpChange(id, true, msgKey);
                    }
                    if (msgKey < 0 || msgKey >= bwp.zpMsgKey) {
                        bwp.zpMsgType = pdsch.sourceMsgType;
                        bwp.zpDir = pdsch.sourceDirection;
                        if (msgKey >= 0) bwp.zpMsgKey = msgKey;
                    }
                }
                if (!pdsch.zpCsiRsReleaseIds.isEmpty()) {
                    for (Integer id : pdsch.zpCsiRsReleaseIds) {
                        if (id != null) bwp.applyZpChange(id, false, msgKey);
                    }
                }
                if (!pdsch.pdcchScramblingIds.isEmpty()) {
                    bwp.pdcchScramblingIds.addAll(pdsch.pdcchScramblingIds);
                    if (msgKey < 0 || msgKey >= bwp.pdcchMsgKey) {
                        bwp.pdcchMsgType = pdsch.sourceMsgType;
                        bwp.pdcchDir = pdsch.sourceDirection;
                        if (msgKey >= 0) bwp.pdcchMsgKey = msgKey;
                    }
                }
            }

            // Merge MAC slices per CellGroup
            for (MacConfigSlice mac : p.macConfigs) {
                MacState state = macStates.get(mac.group);
                if (state == null) {
                    state = new MacState(mac.group);
                    macStates.put(mac.group, state);
                }
                state.merge(mac, msgKey);
            }

            // Merge SRS (deduplicated per group:bwp:resourceId with monotonic msgKey) & NZP-CSI-RS entries
            for (SrsResourceEntry srs : p.srsResources) {
                String srsKey = srs.group.name() + ":" + srs.bwpId + ":" + srs.resourceId;
                SrsState existing = srsStates.get(srsKey);
                if (existing == null || msgKey < 0 || msgKey >= existing.msgKey) {
                    srsStates.put(srsKey, new SrsState(srs, msgKey));
                }
            }
            for (NzpCsiRsEntry entry : p.nzpCsiRsEntries) {
                NzpState st = nzpStates.get(entry.resourceId);
                if (st == null) {
                    st = new NzpState(entry.resourceId);
                    nzpStates.put(entry.resourceId, st);
                }
                if (msgKey < 0 || msgKey >= st.lastMsgKey) {
                    st.lastMsgKey = msgKey;
                    if (entry.released) {
                        st.active = false;
                        st.scramblingId = null;
                    } else {
                        st.active = true;
                        st.scramblingId = entry.scramblingId;
                        st.msgType = p.msgTypeLabel;
                        st.direction = p.direction;
                    }
                }
            }

            // SCG lifecycle (setup/mod vs full release)
            if (p.scgReleased && (msgKey < 0 || msgKey >= lastScgMsgKey)) {
                lastScgMsgKey = msgKey;
                scgActive = false;
                scgSpCellServCellIndex = null;
                releaseGroupSCells(CellGroupType.SCG, msgKey);
                java.util.Iterator<String> it = bwpStates.keySet().iterator();
                while (it.hasNext()) {
                    if (it.next().startsWith("SCG:")) it.remove();
                }
                java.util.Iterator<String> srsIt = srsStates.keySet().iterator();
                while (srsIt.hasNext()) {
                    if (srsIt.next().startsWith("SCG:")) srsIt.remove();
                }
                macStates.remove(CellGroupType.SCG);
            }
            if (p.scgSpCellServCellIndex != null && (msgKey < 0 || msgKey >= scgServCellMsgKey)) {
                scgActive = true;
                scgSpCellServCellIndex = p.scgSpCellServCellIndex;
                scgServCellMsgKey = msgKey;
                scgServCellMsgType = p.msgTypeLabel;
                if (msgKey >= 0) lastScgMsgKey = Math.max(lastScgMsgKey, msgKey);
            }

            // SCell lifecycle (add/mod/release/reuse per CellGroup:sCellIndex)
            for (SCellDelta delta : p.scellDeltas) {
                String scKey = delta.group.name() + ":" + delta.sCellIndex;
                SCellState st = scells.get(scKey);
                if (st == null) {
                    st = new SCellState(delta.group, delta.sCellIndex);
                    scells.put(scKey, st);
                }
                st.apply(delta, msgKey);
            }

            if (p.rrcSetupHasDirectRlfTimers && p.isNrRrcSetup && !p.isNrRrcResume && !p.isNrRrcReconfig) {
                rrcSetupHasDirectRlfTimers = true;
            }
            if (p.rrcSetupMissingPucchPowerControl && p.isNrRrcSetup) {
                boolean anyDeltaF = hasAnyDeltaFInAnyBwp();
                if (!anyDeltaF) rrcSetupMissingPucchPowerControl = true;
            }
            if (hasAnyDeltaFInAnyBwp()) {
                rrcSetupMissingPucchPowerControl = false;
            }

            if (p.hasCsiAperiodicNoTimeRestr) {
                hasCsiAperiodicNoTimeRestr = true;
                aperiodicCsiKey = Math.max(aperiodicCsiKey, msgKey);
                aperiodicCsiMsgType = p.msgTypeLabel;
            }
            if (p.hasCsiNonAperiodic) hasCsiNonAperiodic = true;

            if (p.isNrSib1) hasNrSib1 = true;
            if (p.isNrRrcSetup) hasNrRrcSetup = true;
            if (p.isNrRrcResume) hasNrRrcResume = true;
            if (p.isNrUeCapEnquiry) hasNrUeCapEnquiry = true;
            if (p.isNrRrcReconfig) {
                hasNrRrcReconfig = true;
                if (msgKey >= 0) mergedNrReconfigKeys.add(msgKey);
                else mergedNrReconfigUnkeyedCount++;
            }

            if (p.hsrStatus != HsrStatus.NONE || p.hsrUnrestricted) {
                boolean fromSib1 = broadcastOnly;
                if (!(fromSib1 && p.sib1Complete) && !(fromSib1 && blockedByNewerCompleteSib1)) {
                    if (fromSib1) {
                        if (p.hsrStatus == HsrStatus.CONFIRMED) hsrSib1Status = HsrStatus.CONFIRMED;
                        else if (p.hsrStatus == HsrStatus.CANDIDATE && hsrSib1Status == HsrStatus.NONE) hsrSib1Status = HsrStatus.CANDIDATE;
                        if (p.hsrEvidenceDetail != null) hsrSib1Detail = p.hsrEvidenceDetail;
                    } else {
                        if (p.hsrStatus == HsrStatus.CONFIRMED) hsrDedStatus = HsrStatus.CONFIRMED;
                        else if (p.hsrStatus == HsrStatus.CANDIDATE && hsrDedStatus == HsrStatus.NONE) hsrDedStatus = HsrStatus.CANDIDATE;
                        if (p.hsrEvidenceDetail != null) hsrDedDetail = p.hsrEvidenceDetail;
                    }
                    if (p.hsrUnrestricted) hsrUnrestricted = true;
                }
            }

            // Monotonic DuplexState update: neither old TDD nor old FDD overwrites a newer opposite decision
            boolean allowDuplex = (msgKey < 0 || msgKey >= lastDuplexMsgKey);
            if (p.tddSlotPattern != null && (allowDuplex || (tddSlotPattern == null && !explicitFdd))) {
                tddSlotPattern = p.tddSlotPattern;
                tddSlotDetail = p.tddSlotDetail;
                tddExplanation = p.tddInfo != null ? p.tddInfo.explanation : null;
                explicitFdd = false;
                if (msgKey >= 0) lastDuplexMsgKey = msgKey;
            } else if (p.explicitFdd && (allowDuplex || (tddSlotPattern == null && !explicitFdd))) {
                tddSlotPattern = null;
                tddSlotDetail = null;
                tddExplanation = null;
                explicitFdd = true;
                if (msgKey >= 0) lastDuplexMsgKey = msgKey;
            }

            if (p.redCapStatus != null && !p.sib1Complete && !blockedByNewerCompleteSib1
                    && (allowSib1Update || redCapStatus == null)) {
                redCapStatus = p.redCapStatus;
                redCapInfo = p.redCapInfo;
            }
            if (p.ssbBeamCount != null && !p.sib1Complete && !blockedByNewerCompleteSib1
                    && (allowSib1Update || ssbBeamCount == null)) {
                ssbBeamCount = p.ssbBeamCount;
            }
            if (p.nrFreqShift7p5 && !(broadcastOnly && p.sib1Complete) && !(broadcastOnly && blockedByNewerCompleteSib1)) {
                if (broadcastOnly) freqShiftSib1 = true;
                else freqShiftDed = true;
                if (msgKey >= 0) nrFreqShiftMsgKey = Math.max(nrFreqShiftMsgKey, msgKey);
            }
            recomputeCombined();

            // Primary DSS setup vs explicit release (monotonic by msgKey)
            if (p.primaryLteCrsRelease && (msgKey < 0 || msgKey >= lastPrimaryCrsMsgKey)) {
                nrLteCrsRateMatch = false;
                if (msgKey >= 0) lastPrimaryCrsMsgKey = msgKey;
            } else if (p.primaryLteCrsSetup && (msgKey < 0 || msgKey >= lastPrimaryCrsMsgKey)) {
                nrLteCrsRateMatch = true;
                if (msgKey >= 0) lastPrimaryCrsMsgKey = msgKey;
            }

            if (p.dl1024Qam) dl1024Qam = true;
        }

        private void releaseGroupSCells(CellGroupType group, long msgKey) {
            for (SCellState sc : scells.values()) {
                if (sc.group == group) sc.forceRelease(msgKey);
            }
        }

        /** Evaluates vendor combination rules strictly inside ONE capability enquiry message. */
        private void mergeCapabilityFacts(ParsedSignaling p, long msgKey) {
            Set<Integer> bands = p.requestedNrBands;
            boolean hwSulInMsg = false;
            boolean anySulInMsg = p.hasSulBandRequest;
            if (!bands.isEmpty()) {
                for (Integer b : bands) {
                    if (b != null && SignalingParser.isSulBand(b)) {
                        anySulInMsg = true;
                        if (b != 95 && b != 98) hwSulInMsg = true;
                    }
                }
            } else if (p.hasSulBandRequest) {
                hwSulInMsg = true;
            }
            if (p.hasMaxCarriersRequested && hwSulInMsg) {
                capHwMaxCarrierSul = CapFact.keep(capHwMaxCarrierSul, msgKey, bands);
            }
            if (p.hasEricssonMfbi) {
                capEricssonMfbi = CapFact.keep(capEricssonMfbi, msgKey, bands);
            }
            if (bands.contains(95) && bands.contains(98) && !hwSulInMsg) {
                capZteN95N98Only = CapFact.keep(capZteN95N98Only, msgKey, bands);
            }
            if (p.hasZteBandHint) {
                capZteBands = CapFact.keep(capZteBands, msgKey, bands);
            }
            // Same-enquiry check for Nokia n26/n65 (ZTE Unicom N05 n1+n5+n8+n26+n28+n78 without n65 is not Nokia)
            if (p.hasNokiaBandHint && !(p.hasZteBandHint && !bands.contains(65) && bands.contains(8))) {
                capNokiaBands = CapFact.keep(capNokiaBands, msgKey, bands);
            }
            if (p.hasMaxCarriersRequested && !bands.isEmpty() && !anySulInMsg) {
                capDtMaxCarrierNoSul = CapFact.keep(capDtMaxCarrierNoSul, msgKey, bands);
            }
            if (!bands.isEmpty()) {
                if (capBandChunks.size() >= 8) capBandChunks.remove(0);
                capBandChunks.add(new CapFact(msgKey, bands));
            }
        }

        private BwpState getOrCreateBwp(CellGroupType group, int bwpId, boolean initialBwp) {
            String key = group.name() + ":" + (initialBwp ? "initial" : bwpId);
            BwpState state = bwpStates.get(key);
            if (state == null) {
                state = new BwpState(group, bwpId, initialBwp);
                bwpStates.put(key, state);
            }
            return state;
        }

        private boolean hasAnyDeltaFInAnyBwp() {
            for (BwpState bwp : bwpStates.values()) {
                if (bwp.deltaF != null) return true;
            }
            return false;
        }
    }

    /**
     * Time-ordered station timeline of one physical cell (RAT + ARFCN + PCI).
     *
     * <p>1.3.0: maintains both a {@link Segment} timeline (supporting repeated A→B→A→B visits)
     * and a bounded chronological event log so out-of-order scans, manual history taps, and
     * segment-splitting SIB1 arrivals deterministically attribute every message to its exact
     * station period while enforcing per-event TTL expiry (never reviving expired evidence).
     */
    private static final class Segment {
        long startKey;
        StationEpoch epoch;

        Segment(long startKey, StationEpoch epoch) {
            this.startKey = startKey;
            this.epoch = epoch;
        }
    }

    private enum SlotEventKind {
        SWITCH, LTE, NR, TRUNCATED_NR
    }

    private static final class SlotEvent {
        final SlotEventKind kind;
        final ParsedSignaling parsed;
        final CellContext ctx;
        final String cellId;
        final long msgKey;
        final long ingestedAtMs;
        final long ttlMs;
        final long seq;

        SlotEvent(SlotEventKind kind, ParsedSignaling parsed, CellContext ctx,
                  String cellId, long msgKey, long ingestedAtMs, long ttlMs, long seq) {
            this.kind = kind;
            this.parsed = parsed;
            this.ctx = ctx;
            this.cellId = cellId;
            this.msgKey = msgKey;
            this.ingestedAtMs = ingestedAtMs;
            this.ttlMs = ttlMs;
            this.seq = seq;
        }
    }

    private static final class PhysicalCellSlot {
        static final int MAX_SEGMENTS = 48;
        static final int MAX_EVENTS = 160;
        final List<StationEpoch> epochs = new ArrayList<>();
        final List<Segment> segments = new ArrayList<>();
        final List<SlotEvent> events = new ArrayList<>();
        long maxProcessedKey = -1L;
        long seqGen = 0L;
        long lastTtlMs = 0L;

        private StationEpoch create(String cellId, long key, long nowMs) {
            StationEpoch e = new StationEpoch(cellId, key, nowMs);
            epochs.add(e);
            return e;
        }

        private void addSegment(long key, StationEpoch e) {
            segments.add(new Segment(key, e));
            sortSegments();
            trim();
        }

        private int ownerIndex(long msgKey) {
            int owner = -1;
            for (int i = 0; i < segments.size(); i++) {
                long s = segments.get(i).startKey;
                if (s >= 0 && s <= msgKey) owner = i;
                else if (s > msgKey) break;
            }
            return owner;
        }

        private StationEpoch latestWithId(String id) {
            for (int i = segments.size() - 1; i >= 0; i--) {
                StationEpoch e = segments.get(i).epoch;
                if (id.equals(e.cellId)) return e;
            }
            for (int i = epochs.size() - 1; i >= 0; i--) {
                if (id.equals(epochs.get(i).cellId)) return epochs.get(i);
            }
            return null;
        }

        private StationEpoch freshen(StationEpoch e, long nowMs, long ttlMs) {
            if (ttlMs > 0 && nowMs - e.updatedAtMs > ttlMs) {
                // Fully expired evidence must never be revived by a new ordinary message.
                StationEpoch fresh = new StationEpoch(e.cellId, e.startKey, nowMs);
                fresh.lastCellIdMsgKey = e.lastCellIdMsgKey;
                int idx = epochs.indexOf(e);
                if (idx >= 0) epochs.set(idx, fresh);
                for (Segment s : segments) {
                    if (s.epoch == e) s.epoch = fresh;
                }
                return fresh;
            }
            e.expireStaleParts(nowMs, ttlMs);
            return e;
        }

        private StationEpoch resolveRaw(String id, long msgKey, long nowMs) {
            if (segments.isEmpty()) {
                StationEpoch e = create(id, msgKey, nowMs);
                segments.add(new Segment(msgKey, e));
                return e;
            }
            if (id == null) {
                if (msgKey < 0) return segments.get(segments.size() - 1).epoch;
                int owner = ownerIndex(msgKey);
                return owner >= 0 ? segments.get(owner).epoch : segments.get(0).epoch;
            }
            if (msgKey < 0) {
                StationEpoch last = segments.get(segments.size() - 1).epoch;
                if (id.equals(last.cellId)) return last;
                if (last.cellId == null) {
                    last.cellId = id;
                    return last;
                }
                StationEpoch known = latestWithId(id);
                StationEpoch target = known != null ? known : create(id, msgKey, nowMs);
                if (known != null) target.startNewVisit();
                segments.add(new Segment(Long.MAX_VALUE, target));
                trim();
                return target;
            }

            int owner = ownerIndex(msgKey);
            Segment ownerSeg = owner >= 0 ? segments.get(owner) : null;
            if (ownerSeg != null && id.equals(ownerSeg.epoch.cellId)) {
                if (msgKey > ownerSeg.epoch.lastCellIdMsgKey) ownerSeg.epoch.lastCellIdMsgKey = msgKey;
                return ownerSeg.epoch;
            }
            if (ownerSeg != null && ownerSeg.epoch.cellId == null && latestWithId(id) == null) {
                ownerSeg.epoch.cellId = id;
                ownerSeg.epoch.lastCellIdMsgKey = Math.max(ownerSeg.epoch.lastCellIdMsgKey, msgKey);
                return ownerSeg.epoch;
            }
            Segment next = owner + 1 < segments.size() ? segments.get(owner + 1) : null;
            long ownerLastSeen = ownerSeg != null ? ownerSeg.epoch.lastCellIdMsgKey : -1L;
            boolean ownerNotProvenHere = ownerSeg == null || msgKey > ownerLastSeen;
            if (next != null && ownerNotProvenHere && (id.equals(next.epoch.cellId)
                    || (next.epoch.cellId == null && latestWithId(id) == null))) {
                if (next.epoch.cellId == null) next.epoch.cellId = id;
                next.startKey = msgKey;
                if (msgKey > next.epoch.lastCellIdMsgKey) next.epoch.lastCellIdMsgKey = msgKey;
                return next.epoch;
            }
            // A new station period starts here. Re-visits of a known cell reuse its evidence store.
            StationEpoch known = latestWithId(id);
            StationEpoch target;
            if (known != null) {
                target = known;
                target.startNewVisit();
            } else {
                target = create(id, msgKey, nowMs);
            }
            if (msgKey > target.lastCellIdMsgKey) target.lastCellIdMsgKey = msgKey;
            addSegment(msgKey, target);
            return target;
        }

        private StationEpoch applyEvent(SlotEvent ev, long refNowMs, long activeTtlMs) {
            long effectiveTtl = activeTtlMs > 0 ? activeTtlMs : ev.ttlMs;
            boolean expired = effectiveTtl > 0 && refNowMs - ev.ingestedAtMs > effectiveTtl;
            if (ev.kind == SlotEventKind.SWITCH) {
                if (ev.cellId == null) return null;
                if (ev.msgKey >= 0) {
                    int owner = ownerIndex(ev.msgKey);
                    if (owner >= 0 && ev.cellId.equals(segments.get(owner).epoch.cellId)) {
                        return segments.get(owner).epoch;
                    }
                }
                return resolveRaw(ev.cellId, ev.msgKey, ev.ingestedAtMs);
            }
            if (expired) {
                // Expired signaling payload must NEVER be merged; keep only its cellId timeline marker if present.
                if (ev.cellId != null) {
                    resolveRaw(ev.cellId, ev.msgKey, ev.ingestedAtMs);
                }
                return null;
            }
            StationEpoch epoch = freshen(resolveRaw(ev.cellId, ev.msgKey, ev.ingestedAtMs),
                    ev.ingestedAtMs, effectiveTtl);
            if (ev.kind == SlotEventKind.LTE) {
                epoch.mergeLte(ev.parsed, ev.msgKey, ev.ingestedAtMs);
            } else if (ev.kind == SlotEventKind.NR) {
                epoch.mergeNr(ev.parsed, ev.ctx, ev.msgKey, ev.ingestedAtMs);
            } else if (ev.kind == SlotEventKind.TRUNCATED_NR) {
                if (ev.msgKey >= 0) {
                    if (epoch.truncatedNrKeys.size() > 64) {
                        Long first = epoch.truncatedNrKeys.iterator().next();
                        epoch.truncatedNrKeys.remove(first);
                    }
                    epoch.truncatedNrKeys.add(ev.msgKey);
                } else {
                    epoch.truncatedNrKeys.add(-1L);
                }
                epoch.touch(ev.ingestedAtMs);
            }
            return epoch;
        }

        private void appendEvent(SlotEvent ev) {
            if (ev.msgKey >= 0) {
                if (ev.kind == SlotEventKind.TRUNCATED_NR) {
                    for (int i = 0; i < events.size(); i++) {
                        SlotEvent old = events.get(i);
                        if (old.msgKey == ev.msgKey && old.kind == SlotEventKind.NR) {
                            return; // Already superseded by full decode of the same message key
                        }
                    }
                } else if (ev.kind == SlotEventKind.NR) {
                    for (int i = events.size() - 1; i >= 0; i--) {
                        SlotEvent old = events.get(i);
                        if (old.msgKey == ev.msgKey && old.kind == SlotEventKind.TRUNCATED_NR) {
                            events.remove(i);
                        }
                    }
                }
                // Deduplicate identical repeated reads of the exact same message key & kind
                for (int i = events.size() - 1; i >= 0; i--) {
                    SlotEvent old = events.get(i);
                    if (old.msgKey == ev.msgKey && old.kind == ev.kind
                            && Objects.equals(old.cellId, ev.cellId)
                            && (ev.parsed == null || old.parsed == null
                            || Objects.equals(old.parsed.msgTypeLabel, ev.parsed.msgTypeLabel))) {
                        events.set(i, ev);
                        return;
                    }
                }
            }
            if (events.size() >= MAX_EVENTS) {
                events.remove(0);
            }
            events.add(ev);
        }

        private void pruneExpiredPayloads(long nowMs, long ttlMs) {
            if (ttlMs <= 0) return;
            for (int i = events.size() - 1; i >= 0; i--) {
                SlotEvent old = events.get(i);
                if (old.kind == SlotEventKind.SWITCH) continue;
                if (nowMs - old.ingestedAtMs > ttlMs) {
                    if (old.cellId != null) {
                        events.set(i, new SlotEvent(SlotEventKind.SWITCH, null, null,
                                old.cellId, old.msgKey, old.ingestedAtMs, 0L, old.seq));
                    } else {
                        events.remove(i);
                    }
                }
            }
        }

        private void rebuildChronologically(long nowMs, long ttlMs) {
            Collections.sort(events, new Comparator<SlotEvent>() {
                @Override
                public int compare(SlotEvent a, SlotEvent b) {
                    long ka = a.msgKey < 0 ? Long.MAX_VALUE : a.msgKey;
                    long kb = b.msgKey < 0 ? Long.MAX_VALUE : b.msgKey;
                    int c = Long.compare(ka, kb);
                    if (c != 0) return c;
                    int oa = a.kind == SlotEventKind.SWITCH ? 0 : 1;
                    int ob = b.kind == SlotEventKind.SWITCH ? 0 : 1;
                    if (oa != ob) return Integer.compare(oa, ob);
                    return Long.compare(a.seq, b.seq);
                }
            });
            epochs.clear();
            segments.clear();
            maxProcessedKey = -1L;
            for (int i = 0; i < events.size(); i++) {
                SlotEvent ev = events.get(i);
                applyEvent(ev, nowMs, ttlMs);
                if (ev.msgKey >= 0 && ev.msgKey > maxProcessedKey) {
                    maxProcessedKey = ev.msgKey;
                }
            }
        }

        StationEpoch ingestEvent(SlotEventKind kind, ParsedSignaling parsed, CellContext ctx,
                                 String rawCellId, long msgKey, long nowMs, long ttlMs) {
            lastTtlMs = ttlMs;
            String id = normalizeCellId(rawCellId);
            if (ttlMs > 0) {
                pruneExpiredPayloads(nowMs, ttlMs);
            }
            SlotEvent ev = new SlotEvent(kind, parsed, ctx, id, msgKey, nowMs, ttlMs, ++seqGen);
            boolean outOfOrder = (msgKey >= 0 && maxProcessedKey >= 0 && msgKey < maxProcessedKey);
            appendEvent(ev);
            if (!outOfOrder) {
                StationEpoch epoch = applyEvent(ev, nowMs, ttlMs);
                if (msgKey >= 0 && msgKey > maxProcessedKey) maxProcessedKey = msgKey;
                return epoch;
            }
            rebuildChronologically(nowMs, ttlMs);
            if (id != null) {
                StationEpoch byId = latestWithId(id);
                if (byId != null) return byId;
            }
            int owner = msgKey >= 0 ? ownerIndex(msgKey) : (segments.size() - 1);
            if (owner >= 0 && owner < segments.size()) return segments.get(owner).epoch;
            return segments.isEmpty() ? null : segments.get(segments.size() - 1).epoch;
        }

        StationEpoch markSiteSwitch(String rawNextCellId, long switchKey, long nowMs) {
            String id = normalizeCellId(rawNextCellId);
            if (id == null) return null;
            SlotEvent ev = new SlotEvent(SlotEventKind.SWITCH, null, null, id, switchKey, nowMs, 0L, ++seqGen);
            boolean outOfOrder = (switchKey >= 0 && maxProcessedKey >= 0 && switchKey < maxProcessedKey);
            appendEvent(ev);
            if (!outOfOrder) {
                StationEpoch epoch = applyEvent(ev, nowMs, lastTtlMs);
                if (switchKey >= 0 && switchKey > maxProcessedKey) maxProcessedKey = switchKey;
                return epoch;
            }
            rebuildChronologically(nowMs, lastTtlMs);
            return latestWithId(id);
        }

        /** The segment start of the latest visit of the given store (-1 if unknown). */
        long currentVisitStart(StationEpoch e) {
            for (int i = segments.size() - 1; i >= 0; i--) {
                if (segments.get(i).epoch == e) return segments.get(i).startKey;
            }
            return -1L;
        }

        StationEpoch resolveEpochForQuery(String rawCellIdHint, long ttlMs, long nowMs) {
            if (segments.isEmpty()) return null;
            String cellIdHint = normalizeCellId(rawCellIdHint);
            StationEpoch chosen;
            if (cellIdHint != null) {
                chosen = latestWithId(cellIdHint);
                if (chosen == null) {
                    // A trusted Cell ID that matches no known station must NOT fall back to another
                    // station. Only a fully unlabeled timeline (no known Cell ID at all) is safe.
                    boolean anyLabeled = false;
                    for (StationEpoch e : epochs) {
                        if (e.cellId != null) {
                            anyLabeled = true;
                            break;
                        }
                    }
                    if (anyLabeled) return null;
                    chosen = segments.get(segments.size() - 1).epoch;
                }
            } else {
                chosen = segments.get(segments.size() - 1).epoch;
            }
            if (ttlMs > 0 && nowMs - chosen.updatedAtMs > ttlMs) {
                return null;
            }
            if (!VendorRules.RULE_VERSION.equals(chosen.ruleVersion)) {
                return null;
            }
            return chosen;
        }

        private static String normalizeCellId(String raw) {
            if (raw == null) return null;
            String s = raw.trim().toLowerCase(java.util.Locale.US);
            if (s.isEmpty()) return null;
            try {
                if (s.startsWith("0x")) {
                    return "0x" + Long.toHexString(Long.parseUnsignedLong(s.substring(2), 16));
                }
                boolean allDigits = true;
                boolean allBinary = s.length() >= 16;
                for (int i = 0; i < s.length(); i++) {
                    char c = s.charAt(i);
                    if (!Character.isDigit(c)) allDigits = false;
                    if (c != '0' && c != '1') allBinary = false;
                }
                if (allBinary) {
                    return "0x" + Long.toHexString(Long.parseUnsignedLong(s, 2));
                }
                if (allDigits) {
                    return "0x" + Long.toHexString(Long.parseUnsignedLong(s, 10));
                }
            } catch (NumberFormatException ignored) {
            }
            return s;
        }

        private void sortSegments() {
            Collections.sort(segments, new Comparator<Segment>() {
                @Override
                public int compare(Segment a, Segment b) {
                    long ka = a.startKey < 0 ? Long.MAX_VALUE : a.startKey;
                    long kb = b.startKey < 0 ? Long.MAX_VALUE : b.startKey;
                    return Long.compare(ka, kb);
                }
            });
        }

        private void trim() {
            while (segments.size() > MAX_SEGMENTS) {
                segments.remove(0);
            }
            for (int i = epochs.size() - 1; i >= 0 && epochs.size() > MAX_EPOCHS_PER_CELL; i--) {
                StationEpoch e = epochs.get(i);
                boolean referenced = false;
                for (Segment s : segments) {
                    if (s.epoch == e) {
                        referenced = true;
                        break;
                    }
                }
                if (!referenced) epochs.remove(i);
            }
            while (epochs.size() > MAX_EPOCHS_PER_CELL) {
                StationEpoch oldest = epochs.remove(0);
                for (int i = segments.size() - 1; i >= 0; i--) {
                    if (segments.get(i).epoch == oldest) segments.remove(i);
                }
            }
        }
    }



    private static final class LteMbsfnEntry {
        final String plmn;
        final Integer earfcn;
        final Integer pci;
        final long msgKey;
        final long timestampMs;

        LteMbsfnEntry(String plmn, Integer earfcn, Integer pci, long msgKey, long timestampMs) {
            this.plmn = plmn == null ? "" : plmn;
            this.earfcn = earfcn;
            this.pci = pci;
            this.msgKey = msgKey;
            this.timestampMs = timestampMs;
        }
    }

    private static final class PendingPacket {
        final ParsedSignaling parsed;
        final CellContext ctx;
        final long msgKey;
        final long createdAtMs;

        PendingPacket(ParsedSignaling parsed, CellContext ctx, long msgKey, long createdAtMs) {
            this.parsed = parsed;
            this.ctx = ctx;
            this.msgKey = msgKey;
            this.createdAtMs = createdAtMs;
        }
    }

    private final Map<String, PhysicalCellSlot> lteCells = createLruMap(MAX_CELL_ENTRIES);
    private final Map<String, PhysicalCellSlot> nrCells = createLruMap(MAX_CELL_ENTRIES);
    private final Map<String, LteMbsfnEntry> lteMbsfnCells = createLruMap(MAX_CELL_ENTRIES);
    private final List<PendingPacket> pendingPackets = new ArrayList<>();

    private String currentRatHint = "";
    private String sessionSourceLabel = "当前会话";
    private long cacheTtlMs = DEFAULT_CACHE_TTL_MS;
    private Clock clock = System::currentTimeMillis;

    private static <K, V> Map<K, V> createLruMap(int maxEntries) {
        return new LinkedHashMap<K, V>(32, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > maxEntries;
            }
        };
    }

    public synchronized void setSessionMeta(String sourceLabel, long cacheTtlMs, Clock customClock) {
        if (sourceLabel != null && !sourceLabel.isEmpty()) this.sessionSourceLabel = sourceLabel;
        if (cacheTtlMs >= 0) this.cacheTtlMs = cacheTtlMs;
        if (customClock != null) this.clock = customClock;
    }

    public synchronized void clear() {
        lteCells.clear();
        nrCells.clear();
        lteMbsfnCells.clear();
        pendingPackets.clear();
    }

    public synchronized void invalidateLteCell(Integer earfcn, Integer pci) {
        if (earfcn != null && pci != null) {
            lteCells.remove(buildLteKey("", earfcn, pci));
        }
    }

    public synchronized void invalidateNrCell(Integer nrArfcn, Integer pci) {
        if (nrArfcn != null && pci != null) {
            nrCells.remove(buildNrKey("", nrArfcn, pci));
        }
    }

    public synchronized void markNrSiteSwitch(Integer nrArfcn, Integer pci, String nextCellId, long cursorKey) {
        if (nrArfcn == null || pci == null) return;
        PhysicalCellSlot slot = nrCells.get(buildNrKey("", nrArfcn, pci));
        if (slot != null) {
            slot.markSiteSwitch(nextCellId, cursorKey, clock.nowMs());
        }
    }

    public synchronized void markLteSiteSwitch(Integer earfcn, Integer pci, Long nextEci, long cursorKey) {
        if (earfcn == null || pci == null || nextEci == null) return;
        PhysicalCellSlot slot = lteCells.get(buildLteKey("", earfcn, pci));
        if (slot != null) {
            slot.markSiteSwitch("0x" + Long.toHexString(nextEci), cursorKey, clock.nowMs());
        }
    }

    public synchronized void setRatHint(String rat) {
        currentRatHint = rat == null ? "" : rat;
    }

    public synchronized void ingest(ParsedSignaling parsed, CellContext ctx) {
        ingest(parsed, ctx, -1L);
    }

    public synchronized void ingest(ParsedSignaling parsed, CellContext ctx, long msgKey) {
        if (parsed == null) return;

        // Isolate packets that failed attribution or had invalid/conflicting PCI/frequency
        if (ctx != null && ctx.attributionStatus == AttributionStatus.CONFLICT_ISOLATED) {
            return;
        }
        if (ctx != null && ctx.attributionStatus == AttributionStatus.UNATTRIBUTED) {
            if (!parsed.isTruncated && parsed.hasAnySignal() && parsed.hoppingIdCandidate != null) {
                enqueuePendingPacket(parsed, ctx, msgKey, clock.nowMs());
            }
            return;
        }

        if (parsed.isTruncated) {
            recordTruncatedNr(parsed, ctx, msgKey);
            return;
        }
        if (!parsed.hasAnySignal()) return;

        long now = clock.nowMs();
        String normPlmn = ctx != null ? normalizePlmn(ctx.plmn) : "";
        boolean hasPlmns = !parsed.sib1Plmns.isEmpty();

        boolean hasLteData = (parsed.kind == MessageKind.LTE_SIB1
                || parsed.kind == MessageKind.LTE_SIB2
                || (hasPlmns && !parsed.isNrPacket)
                || parsed.lteVendor != null
                || parsed.lteMbsfnPresent)
                && (ctx == null || BandUtils.isValidLtePci(ctx.ltePci)
                || (ctx.lteEarfcn == null && ctx.ltePci == null && !parsed.packetPciInvalid));

        boolean hasNrData = hasNrSignals(parsed, hasPlmns);

        if (hasLteData) {
            Integer earfcn = ctx != null ? ctx.lteEarfcn : null;
            Integer pci = ctx != null ? ctx.ltePci : null;
            if (!parsed.isLtePacket || BandUtils.isValidLtePci(pci) || (earfcn == null && pci == null)) {
                String lteKey = buildLteKey(normPlmn, earfcn, pci);
                PhysicalCellSlot slot = getOrCreateSlot(lteCells, lteKey);
                String lteCellId = (parsed.isLtePacket && !parsed.isNrPacket && parsed.packetCellId != null)
                        ? parsed.packetCellId
                        : (ctx != null && ctx.lteEci != null && ctx.attributionStatus != AttributionStatus.TARGET
                        ? ("0x" + Long.toHexString(ctx.lteEci)) : null);
                slot.ingestEvent(SlotEventKind.LTE, parsed, ctx, lteCellId, msgKey, now, cacheTtlMs);
                if (parsed.lteMbsfnPresent) {
                    lteMbsfnCells.put(lteKey, new LteMbsfnEntry(normPlmn, earfcn, pci, msgKey, now));
                }
            }
        }

        if (hasNrData) {
            Integer nrArfcn = ctx != null ? ctx.nrArfcn : null;
            Integer nrPci = ctx != null && BandUtils.isValidNrPci(ctx.nrPci) ? ctx.nrPci : null;
            if (BandUtils.isValidNrPci(parsed.targetNrPci)) {
                nrPci = parsed.targetNrPci;
                if (BandUtils.isValidNrArfcn(parsed.targetNrArfcn)) nrArfcn = parsed.targetNrArfcn;
            }
            if (parsed.packetPciInvalid && parsed.targetNrPci == null && nrPci == null) {
                return; // Invalid header PCI and no valid target/serving PCI -> isolate!
            }
            String nrKey = buildNrKey(normPlmn, nrArfcn, nrPci);
            PhysicalCellSlot slot = getOrCreateSlot(nrCells, nrKey);
            String nrCellId = (parsed.isNrPacket && parsed.packetCellId != null)
                    ? parsed.packetCellId
                    : (ctx != null && ctx.attributionStatus != AttributionStatus.TARGET
                    && !BandUtils.isValidNrPci(parsed.targetNrPci) ? ctx.headerCellId : null);
            StationEpoch epoch = slot.ingestEvent(SlotEventKind.NR, parsed, ctx, nrCellId, msgKey, now, cacheTtlMs);

            // Replay any matching buffered pending hoppingId packets belonging to this cell & window
            if (epoch != null && epoch.nrPciVerified && nrPci != null) {
                replayPendingForCell(slot, epoch, nrArfcn, nrPci, msgKey, now);
            }
        }
    }

    private void enqueuePendingPacket(ParsedSignaling parsed, CellContext ctx, long msgKey, long now) {
        if (pendingPackets.size() >= MAX_PENDING_PACKETS) {
            pendingPackets.remove(0);
        }
        pendingPackets.add(new PendingPacket(parsed, ctx, msgKey, now));
    }

    private void replayPendingForCell(PhysicalCellSlot slot, StationEpoch epoch, Integer nrArfcn, Integer nrPci,
                                      long cellMsgKey, long now) {
        if (pendingPackets.isEmpty()) return;
        for (int i = pendingPackets.size() - 1; i >= 0; i--) {
            PendingPacket pp = pendingPackets.get(i);
            if (cacheTtlMs > 0 && now - pp.createdAtMs > cacheTtlMs) {
                pendingPackets.remove(i);
                continue;
            }
            if (!nrPci.equals(pp.parsed.hoppingIdCandidate)) continue;
            if (pp.msgKey >= 0 && cellMsgKey >= 0 && Math.abs(cellMsgKey - pp.msgKey) > 200L) continue;
            if (epoch.cellId != null && pp.parsed.packetCellId != null
                    && !epoch.cellId.equals(PhysicalCellSlot.normalizeCellId(pp.parsed.packetCellId))) {
                continue;
            }
            pendingPackets.remove(i);
            CellContext boundCtx = new CellContext(
                    pp.ctx != null ? pp.ctx.plmn : null, null, null,
                    nrArfcn, nrPci, null, epoch.cellId,
                    epoch.nrServingBand, epoch.nrObservedBeams,
                    AttributionStatus.HOPPING_CANDIDATE, epoch.nrPciVerified,
                    pp.parsed.hoppingIdCandidate);
            slot.ingestEvent(SlotEventKind.NR, pp.parsed, boundCtx, epoch.cellId, pp.msgKey, now, cacheTtlMs);
        }
    }

    private static PhysicalCellSlot getOrCreateSlot(Map<String, PhysicalCellSlot> map, String key) {
        PhysicalCellSlot slot = map.get(key);
        if (slot == null) {
            slot = new PhysicalCellSlot();
            map.put(key, slot);
        }
        return slot;
    }

    private static boolean hasNrSignals(ParsedSignaling parsed, boolean hasPlmns) {
        return (hasPlmns && parsed.isNrPacket)
                || parsed.kind == MessageKind.NR_SIB1
                || parsed.isNrSib1
                || parsed.kind == MessageKind.NR_UE_CAP_ENQUIRY
                || parsed.kind == MessageKind.NR_RRC_SETUP
                || parsed.kind == MessageKind.NR_RRC_RECONFIG
                || parsed.p0Nominal != null
                || parsed.p0NominalWithGrant != null
                || parsed.msg1FrequencyStart != null
                || parsed.hasSib1Sul
                || parsed.hasRanac
                || parsed.imsEmergencySupport
                || parsed.useFullResumeId
                || parsed.isNrUeCapEnquiry
                || !parsed.requestedNrBands.isEmpty()
                || parsed.hasMaxCarriersRequested
                || parsed.hasOmitEnDc
                || parsed.hasRrcSegAllowed
                || parsed.isNrRrcSetup
                || parsed.isNrRrcResume
                || parsed.isNrRrcReconfig
                || parsed.hasAnyNrPucchDeltaF
                || parsed.rrcSetupMissingPucchPowerControl
                || parsed.rrcSetupHasDirectRlfTimers
                || parsed.scgSpCellServCellIndex != null
                || parsed.scgReleased
                || !parsed.bwpPucchConfigs.isEmpty()
                || !parsed.bwpPuschConfigs.isEmpty()
                || !parsed.bwpPdschConfigs.isEmpty()
                || !parsed.srsResources.isEmpty()
                || !parsed.nzpCsiRsEntries.isEmpty()
                || !parsed.macConfigs.isEmpty()
                || !parsed.scellDeltas.isEmpty()
                || parsed.hsrStatus != HsrStatus.NONE
                || parsed.hsrUnrestricted
                || parsed.tddSlotPattern != null
                || parsed.explicitFdd
                || parsed.redCapStatus != null
                || parsed.ssbBeamCount != null
                || parsed.nrFreqShift7p5
                || parsed.nrLteCrsRateMatch
                || parsed.primaryLteCrsSetup
                || parsed.primaryLteCrsRelease
                || parsed.dl1024Qam;
    }

    private void recordTruncatedNr(ParsedSignaling parsed, CellContext ctx, long msgKey) {
        if (parsed.isLtePacket && !parsed.isNrPacket) return;
        if (isLteMode(currentRatHint) || ctx == null) return;
        boolean isNrRat = isNrSaMode(currentRatHint) || isNrNsaMode(currentRatHint);
        if (!parsed.isNrPacket && !isNrRat) return;
        if (parsed.packetPciInvalid) return;
        if (ctx.nrArfcn == null && ctx.nrPci == null && !isNrRat) return;
        if (ctx.nrPci != null && !BandUtils.isValidNrPci(ctx.nrPci)) return;

        long now = clock.nowMs();
        String nrKey = buildNrKey(normalizePlmn(ctx.plmn), ctx.nrArfcn, ctx.nrPci);
        PhysicalCellSlot slot = getOrCreateSlot(nrCells, nrKey);
        slot.ingestEvent(SlotEventKind.TRUNCATED_NR, parsed, ctx,
                parsed.packetCellId != null ? parsed.packetCellId : ctx.headerCellId, msgKey, now, cacheTtlMs);
    }

    public synchronized ResultSnapshot getResult(CellContext ctx) {
        long now = clock.nowMs();
        String rawPlmn = ctx != null ? ctx.plmn : null;
        String normPlmn = normalizePlmn(rawPlmn);
        String roamingShort = lookupRoamingShort(normPlmn);
        String roamingFull = lookupRoamingFull(normPlmn);

        StationEpoch lteEpoch = findLteEpoch(normPlmn,
                ctx != null ? ctx.lteEarfcn : null,
                ctx != null ? ctx.ltePci : null,
                ctx != null && ctx.lteEci != null ? ("0x" + Long.toHexString(ctx.lteEci)) : null,
                now);
        StationEpoch nrEpoch = findNrEpoch(normPlmn,
                ctx != null ? ctx.nrArfcn : null,
                ctx != null ? ctx.nrPci : null,
                ctx != null ? ctx.headerCellId : null,
                now);

        Integer queryNrPci = (ctx != null && BandUtils.isValidNrPci(ctx.nrPci))
                ? ctx.nrPci : (nrEpoch != null ? nrEpoch.nrPci : null);
        Integer queryNrArfcn = (ctx != null && BandUtils.isValidNrArfcn(ctx.nrArfcn))
                ? ctx.nrArfcn : (nrEpoch != null ? nrEpoch.nrArfcn : null);
        Integer queryNrBand = (ctx != null && ctx.nrServingBand != null)
                ? ctx.nrServingBand : (nrEpoch != null ? nrEpoch.nrServingBand : null);
        boolean pciVerified = (ctx != null && ctx.nrPciVerified && BandUtils.isValidNrPci(ctx.nrPci))
                || (nrEpoch != null && nrEpoch.nrPciVerified && BandUtils.isValidNrPci(queryNrPci));

        String lteVendor = lteEpoch != null ? lteEpoch.lteVendor : null;
        PhysicalCellSlot nrSlot = lastQueriedNrSlot;
        boolean bcStale = nrEpoch != null && nrEpoch.broadcastStale(now, cacheTtlMs);
        boolean dedStale = nrEpoch != null && nrEpoch.dedicatedStale(now, cacheTtlMs);
        ScoreBreakdown nrBreakdown = nrEpoch != null
                ? evaluateNrScore(nrEpoch, queryNrArfcn, queryNrPci, queryNrBand, pciVerified, !bcStale, !dedStale)
                : ScoreBreakdown.empty(VendorRules.RULE_VERSION);
        String nrVendor = nrBreakdown.resolvedVendor;

        String tddSlot = nrEpoch != null && !bcStale ? nrEpoch.tddSlotPattern : null;
        String ssbBeams = (nrEpoch != null && !bcStale && nrEpoch.ssbBeamCount != null)
                ? (nrEpoch.ssbBeamCount + "波束")
                : null;
        String redCap = nrEpoch != null && !bcStale ? nrEpoch.redCapStatus : null;
        String dl1024Qam = (nrEpoch != null && !dedStale && nrEpoch.dl1024Qam) ? "支持" : null;
        String hsr = null;
        if (nrEpoch != null && !(bcStale && dedStale)) {
            if (nrEpoch.hsrStatus == HsrStatus.CONFIRMED) hsr = "是";
            else if (nrEpoch.hsrStatus == HsrStatus.CANDIDATE) hsr = "疑似";
        }
        String dss = (bcStale && dedStale) ? null : resolvePrimaryDss(nrEpoch, ctx, normPlmn, now);
        String scellDss = dedStale ? null : formatActiveSCellDss(nrEpoch);

        ResultSnapshot snap = new ResultSnapshot(lteVendor, nrVendor, tddSlot, ssbBeams,
                redCap, dl1024Qam, hsr, dss, roamingShort, roamingFull);
        snap.scellDss = scellDss;
        snap.nrScoreBreakdown = nrBreakdown;
        snap.confidenceLevel = nrBreakdown.confidence;
        snap.conflictSummary = nrBreakdown.conflictSummary;
        snap.registeredPlmn = normPlmn.isEmpty() ? null : normPlmn;
        snap.cacheSource = sessionSourceLabel;

        long latestUpdate = -1L;
        if (nrEpoch != null) latestUpdate = Math.max(latestUpdate, nrEpoch.updatedAtMs);
        if (lteEpoch != null) latestUpdate = Math.max(latestUpdate, lteEpoch.updatedAtMs);
        if (latestUpdate >= 0) snap.cacheAgeMs = Math.max(0L, now - latestUpdate);

        FreqRange fr = BandUtils.resolveServingFreqRange(queryNrBand, queryNrArfcn);
        snap.nrServingBand = queryNrBand;
        if (fr == FreqRange.FR1) snap.nrFreqRangeLabel = "FR1";
        else if (fr == FreqRange.FR2) snap.nrFreqRangeLabel = "FR2 mmWave";

        if (nrEpoch != null) {
            snap.tddSlotDetail = bcStale ? null : nrEpoch.tddSlotDetail;
            snap.tddExplanation = bcStale ? null : nrEpoch.tddExplanation;
            snap.explicitFdd = !bcStale && nrEpoch.explicitFdd;
            snap.hasNrSib1 = !bcStale && nrEpoch.hasNrSib1;
            snap.hasNrAttachSignal = !dedStale && (nrEpoch.hasNrRrcSetup || nrEpoch.hasNrUeCapEnquiry);
            snap.hasNrRrcResume = !dedStale && nrEpoch.hasNrRrcResume;
            snap.hasNrRrcReconfig = !dedStale && nrEpoch.hasNrRrcReconfig;
            snap.hasTruncatedNrSignaling = !dedStale && !nrEpoch.truncatedNrKeys.isEmpty();
            snap.nrReconfigCount = dedStale ? 0
                    : nrEpoch.mergedNrReconfigKeys.size() + nrEpoch.mergedNrReconfigUnkeyedCount;
            snap.ssbConfiguredBeams = bcStale ? null : nrEpoch.ssbBeamCount;
            snap.ssbObservedBeams = (ctx != null && ctx.nrObservedBeams != null)
                    ? ctx.nrObservedBeams : nrEpoch.nrObservedBeams;
            snap.sulDetail = bcStale ? null : buildSulDetail(nrEpoch);
            snap.sulCapabilityNote = dedStale ? null : buildSulCapabilityNote(nrEpoch);
            snap.redCapDetail = bcStale ? null : buildRedCapDetail(nrEpoch);
            snap.redCapShort = bcStale ? null : buildRedCapShort(nrEpoch);
            snap.hsrDetail = hsr == null ? null : buildHsrDetail(nrEpoch);
            snap.dssDetail = buildDssDetail(nrEpoch, dss, scellDss, dedStale);
            if (nrEpoch.dl1024Qam && !dedStale) {
                snap.dl1024QamDetail = "下行PDSCH已配置1024QAM("
                        + (nrEpoch.dl1024QamBwp != null ? nrEpoch.dl1024QamBwp : "SpCell")
                        + ")；实际调度启用需以物理层MCS统计为准";
            }
            if (nrSlot != null) {
                long visitStart = nrSlot.currentVisitStart(nrEpoch);
                if (visitStart >= 0 && visitStart != Long.MAX_VALUE && !nrBreakdown.winningEvidence.isEmpty()) {
                    boolean allFromPriorVisit = true;
                    boolean anyKeyed = false;
                    for (EvidenceItem item : nrBreakdown.winningEvidence) {
                        if (item.effectiveHalfPoints <= 0) continue;
                        if (item.msgKey >= 0) {
                            anyKeyed = true;
                            if (item.msgKey >= visitStart) {
                                allFromPriorVisit = false;
                                break;
                            }
                        }
                    }
                    snap.servedFromCache = anyKeyed && allFromPriorVisit;
                }
            }
        }

        // Strict RAT isolation for PLMN sharing
        List<String> plmnList = null;
        if (isLteMode(currentRatHint)) {
            if (lteEpoch != null && !lteEpoch.plmns.isEmpty()) plmnList = lteEpoch.plmns;
        } else if (isNrSaMode(currentRatHint)) {
            if (nrEpoch != null && !bcStale && !nrEpoch.nrPlmns.isEmpty()) plmnList = nrEpoch.nrPlmns;
        } else {
            if (nrEpoch != null && !bcStale && !nrEpoch.nrPlmns.isEmpty()) plmnList = nrEpoch.nrPlmns;
            else if (lteEpoch != null && !lteEpoch.plmns.isEmpty()) plmnList = lteEpoch.plmns;
        }
        if (plmnList != null && !plmnList.isEmpty()) {
            snap.broadcastPlmns = new ArrayList<>(plmnList);
            Set<String> normPlmns = new HashSet<>();
            boolean hasDomesticPlmn = false;
            for (String pl : plmnList) {
                String norm = normalizePlmn(pl);
                if (!norm.isEmpty()) {
                    normPlmns.add(norm);
                    if (norm.startsWith("460")) hasDomesticPlmn = true;
                }
            }
            boolean isShared = (normPlmns.contains("46000") && normPlmns.contains("46015"))
                    || (normPlmns.contains("46011") && normPlmns.contains("46001"));
            if (isShared) {
                snap.shared = "是";
                snap.sharingDetail = normPlmns.contains("46015") ? "移动/广电共建共享" : "电信/联通共建共享";
            } else if (hasDomesticPlmn) {
                snap.shared = "否";
                snap.sharingDetail = "完整国内广播列表未匹配共建共享";
            }
        }

        if (roamingFull != null) {
            snap.roamingDetail = roamingFull + (normPlmn.isEmpty() ? "" : (" (当前注册PLMN " + normPlmn + ")"));
        }

        // Evidence for UI
        if (lteEpoch != null && lteVendor != null && lteEpoch.lteDeltaF != null) {
            int[] f = lteEpoch.lteDeltaF;
            snap.lteEvidence.add("SIB2 PUCCH功控偏移(Format 1/1b/2/2a/2b) = "
                    + f[0] + "/" + f[1] + "/" + f[2] + "/" + f[3] + "/" + f[4]);
        }
        if (nrVendor != null) {
            for (EvidenceItem item : nrBreakdown.winningEvidence) {
                snap.nrEvidence.add(item.formatCompactEvidenceLine());
            }
        }

        // Cell Roles view (LTE anchor, PCell/PSCell, Active SCells)
        buildCellRoleViews(snap, ctx, lteEpoch, nrEpoch, dss, currentRatHint);

        // Completeness & missing signaling list
        resolveCompleteness(snap, currentRatHint);

        return snap;
    }

    private static void resolveCompleteness(ResultSnapshot snap, String rat) {
        if (isLteMode(rat)) {
            if (snap.lteVendor != null) {
                snap.completenessState = CompletenessState.COMPLETE;
            } else {
                snap.completenessState = CompletenessState.INCOMPLETE;
                snap.missingSignaling.add("LTE SIB2(deltaFList-PUCCH)");
            }
            return;
        }
        if (snap.hasTruncatedNrSignaling && !snap.hasSufficientNrSignaling(rat)) {
            snap.completenessState = CompletenessState.TRUNCATED;
        } else if (snap.hasSufficientNrSignaling(rat)) {
            snap.completenessState = CompletenessState.COMPLETE;
        } else if (!snap.hasNrSib1 && !snap.hasNrAttachSignal && !snap.hasNrRrcResume && !snap.hasNrRrcReconfig) {
            snap.completenessState = CompletenessState.NO_SIGNAL;
        } else {
            snap.completenessState = CompletenessState.INCOMPLETE;
        }

        if (isNrSaMode(rat) && !snap.hasNrSib1) {
            snap.missingSignaling.add("NR SIB1");
        }
        if (!snap.hasNrAttachSignal && !snap.hasNrRrcResume && !snap.hasNrRrcReconfig) {
            snap.missingSignaling.add("NR下行专用信令(RRCSetup/UECapabilityEnquiry/RRCReconfiguration)");
        }
    }

    private static void buildCellRoleViews(ResultSnapshot snap, CellContext ctx,
                                           StationEpoch lteEpoch, StationEpoch nrEpoch,
                                           String primaryDss, String ratHint) {
        boolean isLteOnly = isLteMode(ratHint);
        boolean isNrSa = isNrSaMode(ratHint);
        if (lteEpoch != null && !isNrSa && (isLteOnly || isNrNsaMode(ratHint) || snap.lteVendor != null)) {
            snap.cellRoles.add(new CellRoleEntry(
                    CellRole.LTE_PCELL, CellGroupType.MCG, null,
                    ctx != null ? ctx.lteEarfcn : null,
                    ctx != null ? ctx.ltePci : null,
                    lteEpoch.lteVendor,
                    lteEpoch.lteVendor != null ? ConfidenceLevel.CONFIRMED : ConfidenceLevel.UNKNOWN,
                    null, snap.lteEvidence));
        }
        if (nrEpoch != null && !isLteOnly) {
            CellRole mainNrRole = nrEpoch.scgActive ? CellRole.PSCELL : CellRole.PCELL;
            snap.cellRoles.add(new CellRoleEntry(
                    mainNrRole, nrEpoch.scgActive ? CellGroupType.SCG : CellGroupType.MCG, null,
                    nrEpoch.nrArfcn != null ? nrEpoch.nrArfcn : (ctx != null ? ctx.nrArfcn : null),
                    nrEpoch.nrPci != null ? nrEpoch.nrPci : (ctx != null ? ctx.nrPci : null),
                    snap.nrVendor, snap.confidenceLevel, primaryDss, snap.nrEvidence));

            for (SCellState sc : nrEpoch.scells.values()) {
                if (!sc.active) continue;
                String scDss = sc.lteCrsActive ? "已配置(CRS匹配)" : null;
                List<String> scEv = new ArrayList<>();
                if (sc.lteCrsActive) scEv.add("SCell lte-CRS-ToMatchAround=setup");
                if (sc.dl1024Qam) scEv.add("SCell DL 1024QAM");
                if (sc.tddSlotPattern != null) scEv.add("SCell TDD " + sc.tddSlotPattern);
                String scVendor = null;
                ConfidenceLevel scConf = ConfidenceLevel.UNKNOWN;
                for (EvidenceItem item : snap.nrScoreBreakdown.winningEvidence) {
                    if (item.cellRole == CellRole.SCELL
                            && (sc.group.name() + ":" + sc.sCellIndex).equals(item.bwpScope)) {
                        scVendor = "辅助旁证(" + item.vendor + ")";
                        scConf = ConfidenceLevel.SUSPECTED;
                        scEv.add(item.summary);
                    }
                }
                snap.cellRoles.add(new CellRoleEntry(
                        CellRole.SCELL, sc.group, sc.sCellIndex,
                        sc.ssbArfcn, sc.physCellId, scVendor, scConf, scDss, scEv));
            }
        }
    }

    private static String buildSulDetail(StationEpoch r) {
        // Only the cell's own broadcast configuration counts; capability-enquiry SUL bands are UE queries.
        if (r.hasSib1Sul) {
            return r.sib1SulBand != null ? ("已配置（n" + r.sib1SulBand + "）") : "已配置";
        }
        if (r.sib1CompleteSeen) return "未配置";
        return null;
    }

    private static String buildSulCapabilityNote(StationEpoch r) {
        List<Integer> sulBands = new ArrayList<>();
        for (Integer b : r.requestedNrBands) {
            if (b != null && SignalingParser.isSulBand(b)) sulBands.add(b);
        }
        if (sulBands.isEmpty()) return r.hasNrUeCapEnquiry ? "能力查询未请求SUL频段" : null;
        StringBuilder bs = new StringBuilder("能力查询请求(非小区配置) ");
        for (int i = 0; i < sulBands.size(); i++) {
            if (i > 0) bs.append('/');
            bs.append('n').append(sulBands.get(i));
        }
        return bs.toString();
    }

    private static String buildRedCapShort(StationEpoch r) {
        RedCapInfo info = r.redCapInfo;
        if (info == null || !info.configured || r.redCapStatus == null) return null;
        switch (r.redCapStatus) {
            case "仅1Rx": return "仅1Rx";
            case "仅2Rx": return "仅2Rx";
            case "禁止": return "禁止接入";
            default:
                if ("notBarred".equalsIgnoreCase(info.bar1Rx) && "notBarred".equalsIgnoreCase(info.bar2Rx)) {
                    return "1Rx、2Rx";
                }
                return "已配置";
        }
    }

    private static String buildRedCapDetail(StationEpoch r) {
        if (r.redCapInfo != null && r.redCapInfo.configured) {
            RedCapInfo info = r.redCapInfo;
            List<String> bars = new ArrayList<>();
            if (info.bar1Rx != null) bars.add("1Rx=" + info.bar1Rx);
            if (info.bar2Rx != null) bars.add("2Rx=" + info.bar2Rx);
            if (info.barSingle != null) bars.add("单Rx=" + info.barSingle);
            if (bars.isEmpty()) return info.status + "（未细化1Rx/2Rx接入限制字段）";
            return info.status + "（" + String.join(", ", bars) + "）";
        }
        if (r.hasNrSib1) return "SIB1未观察到RedCap配置(状态未知，不按禁止或不支持下结论)";
        return null;
    }

    private static String buildHsrDetail(StationEpoch r) {
        if (r.hsrStatus == HsrStatus.CONFIRMED || r.hsrStatus == HsrStatus.CANDIDATE) {
            if (r.hsrStatus == HsrStatus.CANDIDATE) {
                return (r.hsrDetail != null ? r.hsrDetail + "；" : "") + "仅受限集配置，不足以单独确认高铁专网";
            }
            return r.hsrDetail;
        }
        return null;
    }

    private static String buildDssDetail(StationEpoch r, String primaryDss, String scellDss, boolean dedStale) {
        List<String> parts = new ArrayList<>();
        if (r.nrLteCrsRateMatch && !dedStale) parts.add("主小区已配置LTE CRS速率匹配");
        else if (r.nrFreqShift7p5) {
            if ("是".equals(primaryDss)) parts.add("7.5kHz频偏 + 同频重叠LTE MBSFN已验证");
            else parts.add("仅见7.5kHz频偏(无同频有效LTE MBSFN，疑似DSS)");
        }
        if (scellDss != null) parts.add("辅小区已配置CRS速率匹配: " + scellDss);
        if (parts.isEmpty()) return null;
        return String.join(" · ", parts);
    }

    private static String formatActiveSCellDss(StationEpoch r) {
        if (r == null || r.scells.isEmpty()) return null;
        List<String> labels = new ArrayList<>();
        for (SCellState sc : r.scells.values()) {
            if (sc.active && sc.lteCrsActive) {
                labels.add(sc.physCellId != null
                        ? ("SCell(" + sc.physCellId + ")")
                        : ("SCell#" + sc.sCellIndex));
            }
        }
        return labels.isEmpty() ? null : String.join(", ", labels);
    }

    private String resolvePrimaryDss(StationEpoch nrEpoch, CellContext ctx, String normPlmn, long now) {
        if (nrEpoch == null) return null;
        if (nrEpoch.nrLteCrsRateMatch) return "是";
        if (!nrEpoch.nrFreqShift7p5) return null;

        // Cross-site MBSFN correlation requires: matching non-empty PLMN, RF spectrum overlap,
        // freshness (key window & TTL), AND cell association (live NSA anchor or identical PCI).
        if (normPlmn.isEmpty()) return "疑似";
        Integer nrArfcn = nrEpoch.nrArfcn != null ? nrEpoch.nrArfcn : (ctx != null ? ctx.nrArfcn : null);
        Integer nrPci = nrEpoch.nrPci != null ? nrEpoch.nrPci : (ctx != null ? ctx.nrPci : null);
        Integer anchorLteEarfcn = ctx != null ? ctx.lteEarfcn : null;
        Integer anchorLtePci = ctx != null ? ctx.ltePci : null;

        for (LteMbsfnEntry mbsfn : lteMbsfnCells.values()) {
            if (!normPlmn.equals(mbsfn.plmn)) continue;
            if (cacheTtlMs > 0 && now - mbsfn.timestampMs > cacheTtlMs) continue;
            if (nrEpoch.nrFreqShiftMsgKey >= 0 && mbsfn.msgKey >= 0
                    && Math.abs(nrEpoch.nrFreqShiftMsgKey - mbsfn.msgKey) > MBSFN_KEY_WINDOW) {
                continue;
            }
            if (!BandUtils.isSpectrumOverlapping(nrArfcn, mbsfn.earfcn)) continue;

            boolean anchorMatch = anchorLteEarfcn != null && anchorLtePci != null
                    && anchorLteEarfcn.equals(mbsfn.earfcn) && anchorLtePci.equals(mbsfn.pci);
            boolean samePci = nrPci != null && mbsfn.pci != null && nrPci.equals(mbsfn.pci);
            if (anchorMatch || samePci) {
                return "是";
            }
        }
        return "疑似";
    }

    // -----------------------------------------------------------------------
    // Rule Extraction into ScoringEngine CandidateHits
    // -----------------------------------------------------------------------

    private static ScoreBreakdown evaluateNrScore(StationEpoch r, Integer nrArfcn, Integer nrPci,
                                                    Integer nrBand, boolean pciVerified) {
        return evaluateNrScore(r, nrArfcn, nrPci, nrBand, pciVerified, true, true);
    }

    private static ScoreBreakdown evaluateNrScore(StationEpoch r, Integer nrArfcn, Integer nrPci,
                                                    Integer nrBand, boolean pciVerified,
                                                    boolean broadcastValid, boolean dedicatedValid) {
        List<CandidateHit> hits = new ArrayList<>();
        FreqRange freqRange = BandUtils.resolveServingFreqRange(nrBand, nrArfcn);

        // 1. UE Capability Enquiry rules (1.3.0: strong/multi-field combos MUST come from ONE enquiry)
        if (r.capHwMaxCarrierSul != null) {
            hits.add(new CandidateHit("NR_HW_CAP_MAXCARRIER_SUL", 0, false,
                    "能力查询含最大载波数 + SUL频段(n80/n81/n83等)",
                    "maxCarriersRequested + bands=" + r.capHwMaxCarrierSul.bands,
                    "UECapabilityEnquiry", Direction.DOWNLINK, r.capHwMaxCarrierSul.msgKey,
                    CellRole.PCELL, "UE_CAP", false, null));
        }
        if (r.capZteN95N98Only != null && !hasHuaweiSulBandRequest(r)) {
            hits.add(new CandidateHit("NR_ZTE_CAP_N95_N98_ONLY", 0, false,
                    "能力查询SUL仅含n95+n98",
                    "bands=" + r.capZteN95N98Only.bands,
                    "UECapabilityEnquiry", Direction.DOWNLINK, r.capZteN95N98Only.msgKey,
                    CellRole.PCELL, "UE_CAP", false, null));
        }
        CapFact zteBandFact = resolveEffectiveZteBandFact(r);
        if (zteBandFact != null) {
            hits.add(new CandidateHit("NR_ZTE_CAP_BANDS", 0, false,
                    formatZteBandEvidence(zteBandFact.bandSet),
                    "bands=" + zteBandFact.bands,
                    "UECapabilityEnquiry", Direction.DOWNLINK, zteBandFact.msgKey,
                    CellRole.PCELL, "UE_CAP", false, null));
        }
        if (r.capEricssonMfbi != null) {
            hits.add(new CandidateHit("NR_ER_CAP_MFBI", 0, false,
                    "能力查询含MFBI频段(n14+n28 / n41+n90)",
                    "bands=" + r.capEricssonMfbi.bands,
                    "UECapabilityEnquiry", Direction.DOWNLINK, r.capEricssonMfbi.msgKey,
                    CellRole.PCELL, "UE_CAP", false, null));
        }

        if (r.hasOmitEnDc) {
            hits.add(new CandidateHit("NR_ER_CAP_OMIT_ENDC", 0, false,
                    "能力查询 omitEN-DC=true", "omitEN-DC=true",
                    "UECapabilityEnquiry", Direction.DOWNLINK, r.omitEnDcKey,
                    CellRole.PCELL, "UE_CAP", false, null));
        }
        if (r.hasRrcSegAllowed) {
            hits.add(new CandidateHit("NR_ER_CAP_RRC_SEG", 0, false,
                    "能力查询允许RRC分段", "rrc-SegAllowed-r16=true",
                    "UECapabilityEnquiry", Direction.DOWNLINK, r.rrcSegKey,
                    CellRole.PCELL, "UE_CAP", false, null));
            hits.add(new CandidateHit("NR_NK_CAP_RRC_SEG", 0, false,
                    "能力查询允许RRC分段", "rrc-SegAllowed-r16=true",
                    "UECapabilityEnquiry", Direction.DOWNLINK, r.rrcSegKey,
                    CellRole.PCELL, "UE_CAP", false, null));
        }
        if (r.capDtMaxCarrierNoSul != null && !r.hasSulBandRequest && !r.hasSib1Sul) {
            hits.add(new CandidateHit("NR_DT_CAP_MAXCARRIER_NOSUL", 0, false,
                    "能力查询含最大载波数且无SUL频段",
                    "maxCarriersRequested + bands=" + r.capDtMaxCarrierNoSul.bands,
                    "UECapabilityEnquiry", Direction.DOWNLINK, r.capDtMaxCarrierNoSul.msgKey,
                    CellRole.PCELL, "UE_CAP", false, null));
        }
        if (isNokiaBandHintEffective(r)) {
            hits.add(new CandidateHit("NR_NK_CAP_BANDS", 0, false,
                    "能力查询含n26/n65",
                    "bands=" + r.capNokiaBands.bands,
                    "UECapabilityEnquiry", Direction.DOWNLINK, r.capNokiaBands.msgKey,
                    CellRole.PCELL, "UE_CAP", false, null));
        }

        // 2. SIB1 rules
        if (r.hasSib1Sul) {
            hits.add(new CandidateHit("NR_HW_SIB1_SUL", 0, false,
                    "SIB1配置了SUL", "supplementaryUplink",
                    "SIB1", Direction.DOWNLINK, r.sib1MsgKey,
                    CellRole.PCELL, "SIB1", false, null));
        }
        if (isHuaweiP0(r)) {
            String p0Val = r.p0Nominal != null
                    ? ("p0-nominal=" + r.p0Nominal + ", p0-WithGrant=" + r.p0NominalWithGrant)
                    : ("p0-WithGrant=" + r.p0NominalWithGrant);
            hits.add(new CandidateHit("NR_HW_SIB1_P0", 0, false,
                    p0Val, p0Val, "SIB1", Direction.DOWNLINK, r.sib1MsgKey,
                    CellRole.PCELL, "SIB1", false, null));
        }
        if (inSet(r.msg1FrequencyStart, 8, 11, 13)) {
            hits.add(new CandidateHit("NR_HW_SIB1_MSG1", 0, false,
                    "msg1-FrequencyStart=" + r.msg1FrequencyStart,
                    "msg1-FrequencyStart=" + r.msg1FrequencyStart,
                    "SIB1", Direction.DOWNLINK, r.sib1MsgKey,
                    CellRole.PCELL, "SIB1", false, null));
        }
        if (eq(r.p0Nominal, -100) && eq(r.p0NominalWithGrant, -74)) {
            hits.add(new CandidateHit("NR_DT_SIB1_P0", 0, false,
                    "p0=-100/-74", "p0-nominal=-100, p0-NominalWithGrant=-74",
                    "SIB1", Direction.DOWNLINK, r.sib1MsgKey,
                    CellRole.PCELL, "SIB1", false, null));
        }
        if (r.useFullResumeId && !r.hasSulBandRequest && !r.hasSib1Sul) {
            hits.add(new CandidateHit("NR_DT_SIB1_FULL_RESUME_ID", 0, false,
                    "SIB1 useFullResumeID=true", "useFullResumeID=true",
                    "SIB1", Direction.DOWNLINK, r.sib1MsgKey,
                    CellRole.PCELL, "SIB1", false, null));
        }
        if (r.imsEmergencySupport && !r.hasSulBandRequest && !r.hasSib1Sul) {
            hits.add(new CandidateHit("NR_DT_SIB1_IMS", 0, false,
                    "SIB1 ims-EmergencySupport=true", "ims-EmergencySupport=true",
                    "SIB1", Direction.DOWNLINK, r.sib1MsgKey,
                    CellRole.PCELL, "SIB1", false, null));
        }
        if (isZteP0Pair(r.p0Nominal, r.p0NominalWithGrant)) {
            hits.add(new CandidateHit("NR_ZTE_SIB1_P0", 0, false,
                    "p0=" + r.p0Nominal + "/" + r.p0NominalWithGrant,
                    "p0-nominal=" + r.p0Nominal + ", p0-WithGrant=" + r.p0NominalWithGrant,
                    "SIB1", Direction.DOWNLINK, r.sib1MsgKey,
                    CellRole.PCELL, "SIB1", false, null));
        }
        if (inSet(r.msg1FrequencyStart, 1, 2, 4)) {
            hits.add(new CandidateHit("NR_ZTE_SIB1_MSG1", 0, false,
                    "msg1-FrequencyStart=" + r.msg1FrequencyStart,
                    "msg1-FrequencyStart=" + r.msg1FrequencyStart,
                    "SIB1", Direction.DOWNLINK, r.sib1MsgKey,
                    CellRole.PCELL, "SIB1", false, null));
        }
        if (r.hasRanac) {
            hits.add(new CandidateHit("NR_ZTE_SIB1_RANAC", 0, false,
                    "SIB1含ranac", "ranac",
                    "SIB1", Direction.DOWNLINK, r.sib1MsgKey,
                    CellRole.PCELL, "SIB1", false, null));
        }
        if (eq(r.p0Nominal, -110) && eq(r.p0NominalWithGrant, -100)) {
            hits.add(new CandidateHit("NR_NK_SIB1_P0", 0, false,
                    "p0=-110/-100", "p0-nominal=-110, p0-NominalWithGrant=-100",
                    "SIB1", Direction.DOWNLINK, r.sib1MsgKey,
                    CellRole.PCELL, "SIB1", false, null));
        }
        if (r.ssbBeamCount != null && r.ssbBeamCount == 1) {
            hits.add(new CandidateHit("NR_ER_SIB1_SINGLE_BEAM", 0, false,
                    "SSB仅单波束", "ssbBeamCount=1",
                    "SIB1", Direction.DOWNLINK, r.sib1MsgKey,
                    CellRole.PCELL, "SIB1", false, null));
        }

        // 3. Per-BWP Scoped Rules
        boolean anyAlpha1 = false;
        boolean anyPartialAlpha = false;
        String alphaMsgType = "RRCReconfiguration";
        Direction alphaDir = Direction.DOWNLINK;
        long alphaMsgKey = -1L;
        String alphaScope = "-";

        for (BwpState bwp : r.bwpStates.values()) {
            CellRole mainRole = bwp.group == CellGroupType.SCG ? CellRole.PSCELL : CellRole.PCELL;
            String scope = bwp.scopeLabel();

            // 3a. PUCCH deltaF within SAME BWP
            if (bwp.deltaF != null) {
                Integer[] f = bwp.deltaF;
                String fVals = formatDeltaF(f);
                if (hasNrPucch(f, 2, 1) && hasNrPucch(f, 3, 3) && f[0] == null && f[1] == null) {
                    hits.add(new CandidateHit("NR_HW_PUCCH_F2_1_F3_3", 0, false,
                            bwp.deltaFMsgType + " PUCCH偏移 f2=1, f3=3 (f0/f1缺省)",
                            fVals, bwp.deltaFMsgType, bwp.deltaFDirection, bwp.deltaFMsgKey,
                            mainRole, scope, false, null));
                }
                if (isZtePucchNew(f)) {
                    hits.add(new CandidateHit("NR_ZTE_PUCCH_NEW", 0, false,
                            bwp.deltaFMsgType + " PUCCH偏移 0/-3/6/0/0",
                            fVals, bwp.deltaFMsgType, bwp.deltaFDirection, bwp.deltaFMsgKey,
                            mainRole, scope, false, null));
                } else if (isZtePucchLegacy(f)) {
                    hits.add(new CandidateHit("NR_ZTE_PUCCH_LEGACY", 0, false,
                            bwp.deltaFMsgType + " PUCCH偏移 f1=-6, f2=7",
                            fVals, bwp.deltaFMsgType, bwp.deltaFDirection, bwp.deltaFMsgKey,
                            mainRole, scope, false, null));
                }
                if (isDatangPucch(f)) {
                    hits.add(new CandidateHit("NR_DT_PUCCH_F3_6", 0, false,
                            bwp.deltaFMsgType + " PUCCH偏移 f3=6, 其余为0",
                            fVals, bwp.deltaFMsgType, bwp.deltaFDirection, bwp.deltaFMsgKey,
                            mainRole, scope, false, null));
                }
                if (isSamsungPucchFr1(f)) {
                    boolean ok = (freqRange == FreqRange.FR1);
                    hits.add(new CandidateHit("NR_SAM_PUCCH_FR1", 0, false,
                            ok ? (bwp.deltaFMsgType + " FR1 PUCCH偏移 7/3/1/9") : (bwp.deltaFMsgType + " PUCCH偏移 7/3/1/9"),
                            fVals, bwp.deltaFMsgType, bwp.deltaFDirection, bwp.deltaFMsgKey,
                            mainRole, scope, !ok,
                            ok ? null : ("当前频段范围(" + freqRange + ")不适用FR1判据")));
                }
                if (isSamsungPucchFr2(f)) {
                    boolean ok = (freqRange == FreqRange.FR2);
                    hits.add(new CandidateHit("NR_SAM_PUCCH_FR2", 0, false,
                            ok ? (bwp.deltaFMsgType + " FR2毫米波 PUCCH偏移 0/0/0/9")
                                    : (bwp.deltaFMsgType + " PUCCH偏移 0/0/0/9(非FR2已抑制)"),
                            fVals, bwp.deltaFMsgType, bwp.deltaFDirection, bwp.deltaFMsgKey,
                            mainRole, scope, !ok,
                            ok ? null : ("当前频段范围(" + freqRange + ")不支持FR2专属判据")));
                }
            }

            // 3b. PUCCH resource sets & SR within SAME BWP
            Set<Integer> s0 = bwp.pucchSets.get(0);
            Set<Integer> s1 = bwp.pucchSets.get(1);
            if (SignalingParser.isExactRangeSet(s0, 0, 7) && SignalingParser.isExactRangeSet(s1, 8, 9)) {
                hits.add(new CandidateHit("NR_ER_PUCCH_SETS", 0, false,
                        "PUCCH资源集(集0=0-7, 集1=8-9)", "set0=0..7, set1=8..9",
                        bwp.pucchSetsMsgType, bwp.pucchSetsDir, bwp.pucchSetsMsgKey,
                        mainRole, scope, false, null));
            }
            if (SignalingParser.isExactRangeSet(s0, 10, 17) && SignalingParser.isExactRangeSet(s1, 1, 8)) {
                hits.add(new CandidateHit("NR_SAM_PUCCH_SETS", 0, false,
                        "PUCCH资源集(集0=10-17, 集1=1-8)", "set0=10..17, set1=1..8",
                        bwp.pucchSetsMsgType, bwp.pucchSetsDir, bwp.pucchSetsMsgKey,
                        mainRole, scope, false, null));
            }
            if (bwp.srResources.contains(31)) {
                hits.add(new CandidateHit("NR_ER_SR_31", 0, false,
                        "SR使用PUCCH资源31", "resource=31",
                        bwp.srMsgType, bwp.srDir, bwp.srMsgKey,
                        mainRole, scope, false, null));
            }
            if (bwp.srResources.contains(8)) {
                hits.add(new CandidateHit("NR_NK_SR_8", 0, false,
                        "SR使用PUCCH资源8", "resource=8",
                        bwp.srMsgType, bwp.srDir, bwp.srMsgKey,
                        mainRole, scope, false, null));
            }

            // 3c. PUSCH alpha, tpc-Accumulation, BetaOffsets within SAME BWP & group
            boolean bwpHasPartial = false;
            boolean bwpHasAlpha1 = false;
            for (String a : bwp.alphas) {
                if ("alpha1".equals(a)) bwpHasAlpha1 = true;
                else bwpHasPartial = true;
                if ("alpha07".equals(a)) {
                    hits.add(new CandidateHit("NR_SAM_PUSCH_ALPHA07", 0, false,
                            "PUSCH路损补偿 alpha07", "alpha=alpha07",
                            bwp.alphaMsgType, bwp.alphaDir, bwp.alphaMsgKey,
                            mainRole, scope, false, null));
                }
            }
            if (bwpHasAlpha1 && !bwpHasPartial) {
                anyAlpha1 = true;
                alphaMsgType = bwp.alphaMsgType;
                alphaDir = bwp.alphaDir;
                alphaMsgKey = Math.max(alphaMsgKey, bwp.alphaMsgKey);
                alphaScope = scope;
            }
            if (Boolean.TRUE.equals(bwp.tpcDisabled)) {
                hits.add(new CandidateHit("NR_ZTE_PUSCH_TPC_DISABLED", 0, false,
                        "PUSCH关闭功率积累(tpc-Accumulation=disabled)", "tpc-Accumulation=disabled",
                        bwp.tpcMsgType, bwp.tpcDir, bwp.tpcMsgKey,
                        mainRole, scope, false, null));
            }
            for (BetaOffsetGroup bg : bwp.betaGroups) {
                Integer[] v = bg.values;
                String bStr = bg.formatValues();
                if (eq(v[0], 10) && eq(v[1], 6) && eq(v[2], 6) && eq(v[3], 10) && eq(v[4], 10)) {
                    hits.add(new CandidateHit("NR_HW_BETA_10_6_6_10_10", 0, false,
                            "Beta偏移(10/6/6/10/10)", bStr,
                            bg.msgType, bg.direction, bwp.betaMsgKey,
                            mainRole, scope + ":" + bg.sourceKind, false, null));
                }
                if (eq(v[0], 9) && eq(v[1], 7) && eq(v[2], 7)
                        && eq(v[3], 14) && eq(v[4], 14) && eq(v[5], 14) && eq(v[6], 14)) {
                    hits.add(new CandidateHit("NR_ZTE_BETA_9_7_7_14", 0, false,
                            "Beta偏移(9/7/7/14/14/14/14)", bStr,
                            bg.msgType, bg.direction, bwp.betaMsgKey,
                            mainRole, scope + ":" + bg.sourceKind, false, null));
                }
                if (eq(v[0], 7) && eq(v[1], 7) && eq(v[2], 7)
                        && eq(v[3], 11) && eq(v[4], 11) && eq(v[5], 11) && eq(v[6], 11)) {
                    hits.add(new CandidateHit("NR_SAM_BETA_7_7_7_11", 0, false,
                            "Beta偏移(7/7/7/11/11/11/11)", bStr,
                            bg.msgType, bg.direction, bwp.betaMsgKey,
                            mainRole, scope + ":" + bg.sourceKind, false, null));
                }
                if (eq(v[0], 11) && eq(v[2], 6)
                        && eq(v[3], 13) && eq(v[4], 13) && eq(v[5], 13) && eq(v[6], 13)) {
                    hits.add(new CandidateHit("NR_NK_BETA_11_X_6_13", 0, false,
                            "Beta偏移(11/*/6/13/13/13/13)", bStr,
                            bg.msgType, bg.direction, bwp.betaMsgKey,
                            mainRole, scope + ":" + bg.sourceKind, false, null));
                }
                if ((eq(v[0], 8) && eq(v[3], 10) && eq(v[5], 7))
                        || (eq(v[0], 8) && eq(v[1], 10) && eq(v[2], 7))) {
                    hits.add(new CandidateHit("NR_ER_BETA_8_10_7", 0, false,
                            "Beta偏移(8/10/7)", bStr,
                            bg.msgType, bg.direction, bwp.betaMsgKey,
                            mainRole, scope + ":" + bg.sourceKind, false, null));
                }
            }

            // 3d. PDSCH DMRS, PDCCH Scrambling, ZP-CSI-RS within SAME DL BWP
            if (bwp.hasDmrsType2Len2) {
                hits.add(new CandidateHit("NR_HW_PDSCH_DMRS_T2_L2", 0, false,
                        "PDSCH DMRS(type2/len2)", "dmrs-Type=type2, maxLength=len2",
                        bwp.dmrsMsgType, bwp.dmrsDir, bwp.dmrsMsgKey,
                        mainRole, scope, false, null));
            }
            if (!bwp.pdcchScramblingIds.isEmpty()) {
                if (pciVerified && BandUtils.isValidNrPci(nrPci)) {
                    int erTarget = nrPci + 1008;
                    if (bwp.pdcchScramblingIds.contains(erTarget)) {
                        hits.add(new CandidateHit("NR_ER_PDCCH_SCRAM_PCI_1008", 0, false,
                                "PDCCH扰码=PCI+1008 (" + erTarget + ")",
                                "pdcch-DMRS-ScramblingID=" + erTarget + ", PCI=" + nrPci,
                                bwp.pdcchMsgType, bwp.pdcchDir, bwp.pdcchMsgKey,
                                mainRole, scope, false, null));
                    }
                    if (bwp.pdcchScramblingIds.contains(nrPci)) {
                        hits.add(new CandidateHit("NR_SAM_PDCCH_SCRAM_EQ_PCI", 0, false,
                                "PDCCH扰码=PCI (" + nrPci + ")",
                                "pdcch-DMRS-ScramblingID=" + nrPci + ", PCI=" + nrPci,
                                bwp.pdcchMsgType, bwp.pdcchDir, bwp.pdcchMsgKey,
                                mainRole, scope, false, null));
                    }
                }
            }
            if (SignalingParser.isEricssonZpCsiRsSet(bwp.zpCsiRsActiveIds)) {
                hits.add(new CandidateHit("NR_ER_ZP_CSIRS", 0, false,
                        "ZP-CSI-RS编号(12/13/16-23)", "ids=" + bwp.zpCsiRsActiveIds,
                        bwp.zpMsgType, bwp.zpDir, bwp.zpMsgKey,
                        mainRole, scope, false, null));
            }
        }

        if (anyAlpha1) {
            if (isEricssonLowPuschP0(r)) {
                hits.add(new CandidateHit("NR_ER_PUSCH_ALPHA1", 3, false,
                        "PUSCH完全补偿路损(alpha1, p0=" + r.p0NominalWithGrant + ")",
                        "alpha=alpha1, p0-NominalWithGrant=" + r.p0NominalWithGrant,
                        alphaMsgType, alphaDir, alphaMsgKey,
                        CellRole.PCELL, alphaScope, false, null));
            } else if (r.p0NominalWithGrant == null) {
                hits.add(new CandidateHit("NR_ER_PUSCH_ALPHA1", 2, false,
                        "PUSCH完全补偿路损(alpha1)", "alpha=alpha1",
                        alphaMsgType, alphaDir, alphaMsgKey,
                        CellRole.PCELL, alphaScope, false, null));
            }
        }

        if (r.rrcSetupMissingPucchPowerControl) {
            hits.add(new CandidateHit("NR_ER_SETUP_NO_PUCCH_PC", 0, false,
                    "RRCSetup含PUCCH配置但无功控配置", "pucch-Config present without pucch-PowerControl",
                    "RRCSetup", Direction.DOWNLINK, -1L,
                    CellRole.PCELL, "MCG:initial", false, null));
        }
        if (r.rrcSetupHasDirectRlfTimers) {
            hits.add(new CandidateHit("NR_HW_SETUP_RLF", 0, false,
                    "RRCSetup直带rlf-TimersAndConstants", "rlf-TimersAndConstants",
                    "RRCSetup", Direction.DOWNLINK, -1L,
                    CellRole.PCELL, "MCG", false, null));
        }

        // 4. MAC CellGroup scoped rules
        for (MacState mac : r.macStates.values()) {
            CellRole macRole = mac.group == CellGroupType.SCG ? CellRole.PSCELL : CellRole.PCELL;
            if ("ms16".equalsIgnoreCase(mac.srProhibitTimer)
                    && "dB1".equalsIgnoreCase(mac.phrTxPowerFactorChange)
                    && "virtual".equalsIgnoreCase(mac.phrModeOtherCg)) {
                hits.add(new CandidateHit("NR_HW_MAC_COMBO", 0, false,
                        "MAC参数组合(ms16/dB1/virtual)",
                        "sr-ProhibitTimer=ms16, dB1, virtual",
                        mac.msgType, mac.direction, mac.msgKey,
                        macRole, mac.group.name(), false, null));
            }
            if ("ms1".equalsIgnoreCase(mac.srProhibitTimer)
                    && "virtual".equalsIgnoreCase(mac.phrModeOtherCg)) {
                hits.add(new CandidateHit("NR_SAM_MAC_COMBO", 0, false,
                        "MAC参数组合(ms1/virtual)",
                        "sr-ProhibitTimer=ms1, phr-ModeOtherCG=virtual",
                        mac.msgType, mac.direction, mac.msgKey,
                        macRole, mac.group.name(), false, null));
            }
            int mask = 0;
            if ("ms16".equalsIgnoreCase(mac.srProhibitTimer)) mask |= SignalingParser.MAC_BIT_SR_PROHIBIT_16;
            if ("sf1280".equalsIgnoreCase(mac.retxBsrTimer)) mask |= SignalingParser.MAC_BIT_RETX_BSR_1280;
            if ("sf100".equalsIgnoreCase(mac.phrPeriodicTimer)) mask |= SignalingParser.MAC_BIT_PHR_PER_100;
            if ("sf50".equalsIgnoreCase(mac.phrProhibitTimer)) mask |= SignalingParser.MAC_BIT_PHR_PROH_50;
            if ("dB3".equalsIgnoreCase(mac.phrTxPowerFactorChange)) mask |= SignalingParser.MAC_BIT_PHR_PWR_DB3;
            if ("real".equalsIgnoreCase(mac.phrModeOtherCg)) mask |= SignalingParser.MAC_BIT_PHR_MODE_REAL;
            if (SignalingParser.isEricssonMacMask(mask)) {
                hits.add(new CandidateHit("NR_ER_MAC_COMBO", 0, false,
                        "MAC参数组合(ms16/sf1280/sf100/sf50/dB3/real)",
                        "retxBSR=sf1280 + Ericsson PHR/SR timers",
                        mac.msgType, mac.direction, mac.msgKey,
                        macRole, mac.group.name(), false, null));
            }
        }

        // 5. SCG SpCell servCellIndex rules (SCG only)
        if (r.scgActive && r.scgSpCellServCellIndex != null) {
            if (r.scgSpCellServCellIndex == 7) {
                hits.add(new CandidateHit("NR_ER_SCG_SERVCELL_7", 0, false,
                        "SCG主辅小区 servCellIndex=7", "secondaryCellGroup.spCellConfig.servCellIndex=7",
                        r.scgServCellMsgType, Direction.DOWNLINK, r.scgServCellMsgKey,
                        CellRole.PSCELL, "SCG", false, null));
            } else if (r.scgSpCellServCellIndex == 8) {
                hits.add(new CandidateHit("NR_SAM_SCG_SERVCELL_8", 0, false,
                        "SCG主辅小区 servCellIndex=8", "secondaryCellGroup.spCellConfig.servCellIndex=8",
                        r.scgServCellMsgType, Direction.DOWNLINK, r.scgServCellMsgKey,
                        CellRole.PSCELL, "SCG", false, null));
            }
        }

        // 6. SRS, NZP-CSI-RS, Aperiodic CSI
        for (SrsState st : r.srsStates.values()) {
            SrsResourceEntry srs = st.entry;
            if (srs.comb2 && srs.startPosition4 && srs.sequenceId0) {
                hits.add(new CandidateHit("NR_ER_SRS_COMBO", 0, false,
                        "SRS配置(comb2/位置4/seqId 0)",
                        "srs-ResourceId=" + srs.resourceId + ", comb2, start=4, seqId=0",
                        "RRCReconfiguration", Direction.DOWNLINK, st.msgKey,
                        srs.group == CellGroupType.SCG ? CellRole.PSCELL : CellRole.PCELL,
                        srs.group.name() + ":bwp" + srs.bwpId, false, null));
                break;
            }
        }

        if (pciVerified && BandUtils.isValidNrPci(nrPci)) {
            Set<Integer> matchedNzpIds = new TreeSet<>();
            long nzpKey = -1L;
            String nzpMsgType = "RRCReconfiguration";
            for (NzpState nz : r.nzpStates.values()) {
                if (nz.active && nz.resourceId >= 36 && nz.scramblingId != null
                        && nz.scramblingId == nrPci + nz.resourceId) {
                    matchedNzpIds.add(nz.resourceId);
                    nzpKey = Math.max(nzpKey, nz.lastMsgKey);
                    nzpMsgType = nz.msgType;
                }
            }
            if (!matchedNzpIds.isEmpty()) {
                int cnt = matchedNzpIds.size();
                int hp = cnt >= 3 ? 10 : (cnt == 2 ? 7 : 4);
                boolean strong = cnt >= 3;
                hits.add(new CandidateHit("NR_ZTE_NZP_CSIRS_ID_SCRAM", hp, strong,
                        "NZP-CSI-RS扰码=PCI+ID (" + cnt + "个有效资源)",
                        "PCI=" + nrPci + ", activeIDs=" + matchedNzpIds,
                        nzpMsgType, Direction.DOWNLINK, nzpKey,
                        CellRole.PCELL, "CSI-RS", false, null));
            }
        }

        if (r.hasCsiAperiodicNoTimeRestr && !r.hasCsiNonAperiodic) {
            hits.add(new CandidateHit("NR_ER_APERIODIC_CSI", 0, false,
                    "仅非周期CSI且未开timeRestriction",
                    "aperiodic + timeRestriction=notConfigured",
                    r.aperiodicCsiMsgType, Direction.DOWNLINK, r.aperiodicCsiKey,
                    CellRole.PCELL, "CSI-Report", false, null));
        }

        // 7. SCell auxiliary rules (evaluated on active SCells' own PCI)
        for (SCellState sc : r.scells.values()) {
            if (!sc.active || !BandUtils.isValidNrPci(sc.physCellId)) continue;
            String scScope = sc.group.name() + ":" + sc.sCellIndex;
            int erScTarget = sc.physCellId + 1008;
            if (sc.pdcchScramblingIds.contains(erScTarget)) {
                hits.add(new CandidateHit("NR_ER_SCELL_SCRAM_PCI_1008", 0, false,
                        "SCell#" + sc.sCellIndex + " PDCCH扰码=SCell PCI+1008 (" + erScTarget + ")",
                        "scellPci=" + sc.physCellId + ", scram=" + erScTarget,
                        "RRCReconfiguration", Direction.DOWNLINK, sc.lastConfigMsgKey,
                        CellRole.SCELL, scScope, false, null));
            }
            if (sc.pdcchScramblingIds.contains(sc.physCellId)) {
                hits.add(new CandidateHit("NR_SAM_SCELL_SCRAM_EQ_PCI", 0, false,
                        "SCell#" + sc.sCellIndex + " PDCCH扰码=SCell PCI (" + sc.physCellId + ")",
                        "scellPci=" + sc.physCellId + ", scram=" + sc.physCellId,
                        "RRCReconfiguration", Direction.DOWNLINK, sc.lastConfigMsgKey,
                        CellRole.SCELL, scScope, false, null));
            }
        }

        if (!broadcastValid || !dedicatedValid) {
            // 1.3.0: expired evidence classes never participate in scoring.
            List<CandidateHit> valid = new ArrayList<>();
            for (CandidateHit h : hits) {
                VendorRules.RuleDef def = VendorRules.get(h.ruleId);
                boolean sib1 = def != null && VendorRules.GRP_SIB1.equals(def.group);
                if (sib1 ? broadcastValid : dedicatedValid) valid.add(h);
            }
            hits = valid;
        }
        return ScoringEngine.evaluate(hits);
    }

    // -----------------------------------------------------------------------
    // Slot Lookup & Legacy Helper Predicates
    // -----------------------------------------------------------------------

    private StationEpoch findLteEpoch(String normPlmn, Integer earfcn, Integer pci,
                                      String eciHint, long nowMs) {
        if (earfcn != null && pci != null) {
            PhysicalCellSlot slot = lteCells.get(buildLteKey(normPlmn, earfcn, pci));
            return slot != null ? slot.resolveEpochForQuery(eciHint, cacheTtlMs, nowMs) : null;
        }
        PhysicalCellSlot slot = lteCells.get(buildLteKey(normPlmn, null, null));
        if (slot == null && !normPlmn.isEmpty()) {
            slot = lteCells.get(buildLteKey("", null, null));
        }
        return slot != null ? slot.resolveEpochForQuery(eciHint, cacheTtlMs, nowMs) : null;
    }

    private StationEpoch findNrEpoch(String normPlmn, Integer nrArfcn, Integer pci,
                                     String cellIdHint, long nowMs) {
        lastQueriedNrSlot = null;
        if (nrArfcn != null && pci != null) {
            PhysicalCellSlot slot = nrCells.get(buildNrKey(normPlmn, nrArfcn, pci));
            lastQueriedNrSlot = slot;
            return slot != null ? slot.resolveEpochForQuery(cellIdHint, cacheTtlMs, nowMs) : null;
        }
        PhysicalCellSlot slot = nrCells.get(buildNrKey(normPlmn, null, null));
        if (slot == null && !normPlmn.isEmpty()) {
            slot = nrCells.get(buildNrKey("", null, null));
        }
        lastQueriedNrSlot = slot;
        return slot != null ? slot.resolveEpochForQuery(cellIdHint, cacheTtlMs, nowMs) : null;
    }

    private PhysicalCellSlot lastQueriedNrSlot;

    private static String buildLteKey(String normPlmn, Integer earfcn, Integer pci) {
        if (earfcn != null && pci != null) {
            return "LTE:" + earfcn + ":" + pci;
        }
        return normPlmn.isEmpty() ? "LTE:ACTIVE" : ("LTE:ACTIVE:" + normPlmn);
    }

    static String nrCellKey(CellContext ctx) {
        if (ctx == null || !BandUtils.isValidNrPci(ctx.nrPci)) return null;
        return BandUtils.isValidNrArfcn(ctx.nrArfcn)
                ? ("NR:" + ctx.nrArfcn + ":" + ctx.nrPci)
                : ("NR:PCI:" + ctx.nrPci);
    }

    private static String buildNrKey(String normPlmn, Integer nrArfcn, Integer pci) {
        if (nrArfcn != null && pci != null) {
            return "NR:" + nrArfcn + ":" + pci;
        }
        return normPlmn.isEmpty() ? "NR:ACTIVE" : ("NR:ACTIVE:" + normPlmn);
    }

    private static boolean isEricssonLowPuschP0(StationEpoch r) {
        return r.p0NominalWithGrant != null
                && r.p0NominalWithGrant >= -104
                && r.p0NominalWithGrant <= -92
                && !isZteP0Pair(r.p0Nominal, r.p0NominalWithGrant);
    }

    private static boolean isHuaweiP0(StationEpoch r) {
        return eq(r.p0NominalWithGrant, -74)
                && (r.p0Nominal == null || eq(r.p0Nominal, -100));
    }

    private static boolean hasHuaweiSulBandRequest(StationEpoch r) {
        if (!r.requestedNrBands.isEmpty()) {
            for (Integer band : r.requestedNrBands) {
                if (band != null && SignalingParser.isSulBand(band) && band != 95 && band != 98) {
                    return true;
                }
            }
            return false;
        }
        return r.hasSulBandRequest;
    }

    private static boolean isZteN95N98OnlySul(StationEpoch r) {
        if (!r.requestedNrBands.contains(95) || !r.requestedNrBands.contains(98)) return false;
        for (Integer band : r.requestedNrBands) {
            if (band != null && SignalingParser.isSulBand(band) && band != 95 && band != 98) return false;
        }
        return true;
    }

    private static boolean isNokiaBandHintEffective(StationEpoch r) {
        return r.capNokiaBands != null;
    }

    private static CapFact resolveEffectiveZteBandFact(StationEpoch r) {
        if (hasHuaweiSulBandRequest(r)
                || r.capEricssonMfbi != null
                || r.hasOmitEnDc
                || r.hasMaxCarriersRequested
                || isNokiaBandHintEffective(r)) {
            return null;
        }
        if (r.capZteBands != null) {
            return r.capZteBands;
        }
        // Only for the 1.0-pt weak operator band hint (never strong): allow consecutive split band
        // enquiries within 20 keys (e.g. n1+n78 followed immediately by n5+n8).
        for (int i = r.capBandChunks.size() - 1; i >= 1; i--) {
            CapFact b = r.capBandChunks.get(i);
            CapFact a = r.capBandChunks.get(i - 1);
            if (a.msgKey >= 0 && b.msgKey >= 0 && Math.abs(b.msgKey - a.msgKey) > 20L) continue;
            Set<Integer> union = new LinkedHashSet<>(a.bandSet);
            union.addAll(b.bandSet);
            boolean cmcc = union.contains(28) && union.contains(41) && union.contains(79);
            boolean ctcu = union.contains(1) && union.contains(78) && (union.contains(5) || union.contains(8));
            if (cmcc || ctcu) {
                long key = (a.msgKey >= 0 && b.msgKey >= 0) ? Math.max(a.msgKey, b.msgKey)
                        : (b.msgKey >= 0 ? b.msgKey : a.msgKey);
                return new CapFact(key, union);
            }
        }
        return null;
    }

    private static String formatZteBandEvidence(Set<Integer> bands) {
        List<String> parts = new ArrayList<>();
        if (bands.contains(1) && bands.contains(78) && (bands.contains(5) || bands.contains(8))) {
            if (bands.contains(5) && bands.contains(8)) parts.add("n1+n5+n8+n78");
            else if (bands.contains(5)) parts.add("n1+n5+n78");
            else parts.add("n1+n8+n78");
        }
        if (bands.contains(28) && bands.contains(41) && bands.contains(79)) {
            parts.add("n28+n41+n79");
        }
        for (Integer b : bands) {
            if (b != null && b >= 257) {
                parts.add("毫米波");
                break;
            }
        }
        if (parts.isEmpty()) return "能力查询频段组合(n1/n5/n8/n78 / n28/n41/n79)";
        return "能力查询频段组合(" + String.join(" / ", parts) + ")";
    }

    private static String formatBandSet(Set<Integer> bands) {
        List<Integer> sorted = new ArrayList<>(bands);
        Collections.sort(sorted);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < sorted.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('n').append(sorted.get(i));
        }
        return sb.toString();
    }

    private static String formatDeltaF(Integer[] f) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5; i++) {
            if (i > 0) sb.append('/');
            sb.append('f').append(i).append('=').append(f[i] != null ? f[i] : "-");
        }
        return sb.toString();
    }

    private static boolean isZteP0Pair(Integer a, Integer b) {
        if (a == null || b == null) return false;
        return (a == -76 && (b == -96 || b == -100 || b == -104))
                || (b == -76 && (a == -96 || a == -100 || a == -104));
    }

    private static boolean isZtePucchLegacy(Integer[] f) {
        if (f == null || !eq(f[1], -6) || !eq(f[2], 7)) return false;
        return (f[0] == null || f[0] == 0) && (f[3] == null || f[3] == 0) && (f[4] == null || f[4] == 0);
    }

    private static boolean isZtePucchNew(Integer[] f) {
        return f != null && eq(f[0], 0) && eq(f[1], -3) && eq(f[2], 6) && eq(f[3], 0) && eq(f[4], 0);
    }

    private static boolean isSamsungPucchFr1(Integer[] f) {
        return f != null && eq(f[0], 7) && eq(f[1], 3) && eq(f[2], 1) && eq(f[3], 9);
    }

    private static boolean isSamsungPucchFr2(Integer[] f) {
        return f != null && eq(f[0], 0) && eq(f[1], 0) && eq(f[2], 0) && eq(f[3], 9);
    }

    private static boolean isDatangPucch(Integer[] f) {
        if (f == null || !eq(f[3], 6)) return false;
        boolean anyZero = false;
        for (int idx : new int[]{0, 1, 2, 4}) {
            if (f[idx] != null) {
                if (f[idx] != 0) return false;
                anyZero = true;
            }
        }
        return anyZero;
    }

    private static boolean hasNrPucch(Integer[] f, int index, int expected) {
        return f != null && index >= 0 && index < f.length && f[index] != null && f[index] == expected;
    }

    private static boolean eq(Integer v, int target) {
        return v != null && v == target;
    }

    private static boolean inSet(Integer v, int a, int b, int c) {
        return v != null && (v == a || v == b || v == c);
    }
}
