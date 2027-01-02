package com.nsgmod.networkid;

import com.nsgmod.networkid.NetworkIdEngine.CellContext;
import com.nsgmod.networkid.NetworkIdEngine.ResultSnapshot;
import com.nsgmod.networkid.ScoringEngine.CandidateHit;
import com.nsgmod.networkid.SignalingModels.CellRole;
import com.nsgmod.networkid.SignalingModels.CellRoleEntry;
import com.nsgmod.networkid.SignalingModels.Direction;
import com.nsgmod.networkid.SignalingModels.EvidenceItem;
import com.nsgmod.networkid.SignalingModels.ScoreBreakdown;
import com.nsgmod.networkid.SignalingModels.VendorScore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * User-triggered sanitized sample exporter and round-trip JSON verifier.
 * Strips IMSI, IMEI, ICCID, phone numbers, GUTI/S-TMSI, coordinates, real global cell IDs,
 * and file paths; applies consistent PCI + correlated scrambling transformations;
 * and discloses ARFCN/configuration identifiability.
 */
public final class SampleExporter {

    public static final String SCHEMA_VERSION = "1.0";
    public static final String PRIVACY_NOTICE =
            "隐私提示：本样本已自动脱敏并移除 IMSI/IMEI/ICCID/手机号/GUTI/位置/真实全局小区ID/个人路径，"
                    + "默认不导出整段原始信令，并对 PCI 与关联扰码做一致变换；但保留的频点(ARFCN)、"
                    + "频段与部分空口参数结合外部位置信息时仍具一定可识别性。";

    private static final Pattern P_SENSITIVE_KV = Pattern.compile(
            "(?im)\\b(imsi|imei|imeisv|meid|iccid|msisdn|supi|suci|guti|m-tmsi|5g-s-tmsi|s-tmsi|tmsi|c-rnti|rnti|lat|lon|latitude|longitude)\\b\\s*[:=]\\s*[^\\r\\n,;}\\]]+");
    private static final Pattern P_GLOBAL_CELL_KV = Pattern.compile(
            "(?im)\\b(cellIdentity|NR Global Cell Identity|gci|eci|nci|trackingAreaCode|tac)\\b\\s*[:=]\\s*[^\\r\\n,;}\\]]+");
    private static final Pattern P_WIN_PATH = Pattern.compile("[A-Za-z]:\\\\[^\\s\"'<>|]+");
    private static final Pattern P_UNIX_PATH = Pattern.compile("/(?:storage|sdcard|data|mnt|home|Users|emulated)/[^\\s\"'<>|]+");
    private static final Pattern P_COORDS = Pattern.compile("(?<![\\d.])-?\\d{1,3}\\.\\d{4,}\\s*,\\s*-?\\d{1,3}\\.\\d{4,}(?![\\d.])");
    private static final Pattern P_LONG_ID = Pattern.compile("(?<![0-9.-])\\d{11,20}(?![0-9.-])");
    private static final Pattern P_PCI_SCRAM_NUM = Pattern.compile("(?i)(scram(?:blingID)?=|PCI\\+|PCI=)([-]?\\d+)");

    public static final class ExportRuleFact {
        public final String ruleId;
        public final String group;
        public final int customHalfPoints;
        public final boolean customStrong;
        public final String summary;
        public final String fieldValues;
        public final String msgType;
        public final Direction direction;
        public final long relativeKey;
        public final CellRole cellRole;
        public final String bwpScope;
        public final int effectiveHalfPoints;
        public final String note;

        public ExportRuleFact(String ruleId, String group, int customHalfPoints, boolean customStrong,
                              String summary, String fieldValues, String msgType, Direction direction,
                              long relativeKey, CellRole cellRole, String bwpScope,
                              int effectiveHalfPoints, String note) {
            this.ruleId = ruleId;
            this.group = group;
            this.customHalfPoints = customHalfPoints;
            this.customStrong = customStrong;
            this.summary = summary;
            this.fieldValues = fieldValues;
            this.msgType = msgType;
            this.direction = direction;
            this.relativeKey = relativeKey;
            this.cellRole = cellRole;
            this.bwpScope = bwpScope;
            this.effectiveHalfPoints = effectiveHalfPoints;
            this.note = note;
        }
    }

    public static final class ExportSample {
        public final String schemaVersion;
        public final String ruleVersion;
        public final String appVersion;
        public final String mode;
        public final String rat;
        public final long relativeDurationMs;
        public final String anonymousCellRef;
        public final Integer lteEarfcn;
        public final Integer nrArfcn;
        public final Integer nrServingBand;
        public final int pciShift;
        public final Integer transformedLtePci;
        public final Integer transformedNrPci;
        public final String lteVendor;
        public final String nrVendor;
        public final String confidence;
        public final String completeness;
        public final String conflictSummary;
        public final String tddSlot;
        public final boolean explicitFdd;
        public final String shared;
        public final String dss;
        public final String scellDss;
        public final String hsr;
        public final String dl1024Qam;
        public final String redCap;
        public final String userLabel;
        public final String privacyNotice;
        public final List<ExportRuleFact> facts;

        public ExportSample(String schemaVersion, String ruleVersion, String appVersion,
                            String mode, String rat, long relativeDurationMs,
                            String anonymousCellRef, Integer lteEarfcn, Integer nrArfcn,
                            Integer nrServingBand, int pciShift, Integer transformedLtePci,
                            Integer transformedNrPci, String lteVendor, String nrVendor,
                            String confidence, String completeness, String conflictSummary,
                            String tddSlot, boolean explicitFdd, String shared, String dss,
                            String scellDss, String hsr, String dl1024Qam, String redCap,
                            String userLabel, String privacyNotice, List<ExportRuleFact> facts) {
            this.schemaVersion = schemaVersion;
            this.ruleVersion = ruleVersion;
            this.appVersion = appVersion;
            this.mode = mode;
            this.rat = rat;
            this.relativeDurationMs = relativeDurationMs;
            this.anonymousCellRef = anonymousCellRef;
            this.lteEarfcn = lteEarfcn;
            this.nrArfcn = nrArfcn;
            this.nrServingBand = nrServingBand;
            this.pciShift = pciShift;
            this.transformedLtePci = transformedLtePci;
            this.transformedNrPci = transformedNrPci;
            this.lteVendor = lteVendor;
            this.nrVendor = nrVendor;
            this.confidence = confidence;
            this.completeness = completeness;
            this.conflictSummary = conflictSummary;
            this.tddSlot = tddSlot;
            this.explicitFdd = explicitFdd;
            this.shared = shared;
            this.dss = dss;
            this.scellDss = scellDss;
            this.hsr = hsr;
            this.dl1024Qam = dl1024Qam;
            this.redCap = redCap;
            this.userLabel = userLabel;
            this.privacyNotice = privacyNotice;
            this.facts = Collections.unmodifiableList(new ArrayList<>(facts));
        }

        public String formatReadableSummary() {
            StringBuilder sb = new StringBuilder();
            sb.append("=== NSG 网络识别脱敏样本 ===\n");
            sb.append("格式版本: ").append(schemaVersion).append(" | 规则版本: ").append(ruleVersion)
                    .append(" | 应用版本: ").append(appVersion).append('\n');
            sb.append("采集模式: ").append(mode).append(" | 制式: ").append(rat)
                    .append(" | 相对时长: ").append(relativeDurationMs).append(" ms\n");
            sb.append("匿名小区: ").append(anonymousCellRef)
                    .append(" | NR频点: ").append(nrArfcn != null ? nrArfcn : "-")
                    .append(" | 变换后NR PCI: ").append(transformedNrPci != null ? transformedNrPci : "-")
                    .append(" (偏移 +").append(pciShift).append(")\n");
            if (lteEarfcn != null || transformedLtePci != null) {
                sb.append("LTE频点: ").append(lteEarfcn != null ? lteEarfcn : "-")
                        .append(" | 变换后LTE PCI: ").append(transformedLtePci != null ? transformedLtePci : "-")
                        .append('\n');
            }
            sb.append("4G设备商: ").append(lteVendor != null ? lteVendor : "-")
                    .append(" | 5G设备商: ").append(nrVendor != null ? nrVendor : "未识别")
                    .append(" [").append(confidence).append("]\n");
            sb.append("完整性: ").append(completeness).append('\n');
            if (conflictSummary != null) sb.append("冲突说明: ").append(conflictSummary).append('\n');
            if (userLabel != null && !userLabel.isEmpty()) sb.append("人工标注: ").append(userLabel).append('\n');
            sb.append("\n命中规则与脱敏参数(").append(facts.size()).append("):\n");
            for (ExportRuleFact f : facts) {
                sb.append(" - [").append(f.ruleId).append("] ").append(f.summary)
                        .append(" | eff=").append(EvidenceItem.formatPoints(f.effectiveHalfPoints))
                        .append(" | vals=").append(f.fieldValues)
                        .append(" | src=").append(f.msgType)
                        .append(" | role=").append(f.cellRole).append('\n');
            }
            sb.append('\n').append(privacyNotice).append('\n');
            return sb.toString();
        }

        public String toJson() {
            StringBuilder sb = new StringBuilder();
            sb.append("{\n");
            kv(sb, "schemaVersion", schemaVersion, true);
            kv(sb, "ruleVersion", ruleVersion, true);
            kv(sb, "appVersion", appVersion, true);
            kv(sb, "mode", mode, true);
            kv(sb, "rat", rat, true);
            kvNum(sb, "relativeDurationMs", relativeDurationMs, true);
            kv(sb, "anonymousCellRef", anonymousCellRef, true);
            kvOptInt(sb, "lteEarfcn", lteEarfcn, true);
            kvOptInt(sb, "nrArfcn", nrArfcn, true);
            kvOptInt(sb, "nrServingBand", nrServingBand, true);
            kvNum(sb, "pciShift", pciShift, true);
            kvOptInt(sb, "transformedLtePci", transformedLtePci, true);
            kvOptInt(sb, "transformedNrPci", transformedNrPci, true);
            kv(sb, "lteVendor", lteVendor, true);
            kv(sb, "nrVendor", nrVendor, true);
            kv(sb, "confidence", confidence, true);
            kv(sb, "completeness", completeness, true);
            kv(sb, "conflictSummary", conflictSummary, true);
            kv(sb, "tddSlot", tddSlot, true);
            kvBool(sb, "explicitFdd", explicitFdd, true);
            kv(sb, "shared", shared, true);
            kv(sb, "dss", dss, true);
            kv(sb, "scellDss", scellDss, true);
            kv(sb, "hsr", hsr, true);
            kv(sb, "dl1024Qam", dl1024Qam, true);
            kv(sb, "redCap", redCap, true);
            kv(sb, "userLabel", userLabel, true);
            kv(sb, "privacyNotice", privacyNotice, true);
            sb.append("  \"facts\": [\n");
            for (int i = 0; i < facts.size(); i++) {
                ExportRuleFact f = facts.get(i);
                sb.append("    {\n");
                sb.append("      \"ruleId\": ").append(jsonStr(f.ruleId)).append(",\n");
                sb.append("      \"group\": ").append(jsonStr(f.group)).append(",\n");
                sb.append("      \"customHalfPoints\": ").append(f.customHalfPoints).append(",\n");
                sb.append("      \"customStrong\": ").append(f.customStrong).append(",\n");
                sb.append("      \"summary\": ").append(jsonStr(f.summary)).append(",\n");
                sb.append("      \"fieldValues\": ").append(jsonStr(f.fieldValues)).append(",\n");
                sb.append("      \"msgType\": ").append(jsonStr(f.msgType)).append(",\n");
                sb.append("      \"direction\": ").append(jsonStr(f.direction.name())).append(",\n");
                sb.append("      \"relativeKey\": ").append(f.relativeKey).append(",\n");
                sb.append("      \"cellRole\": ").append(jsonStr(f.cellRole.name())).append(",\n");
                sb.append("      \"bwpScope\": ").append(jsonStr(f.bwpScope)).append(",\n");
                sb.append("      \"effectiveHalfPoints\": ").append(f.effectiveHalfPoints).append(",\n");
                sb.append("      \"note\": ").append(jsonStr(f.note)).append("\n");
                sb.append("    }").append(i + 1 < facts.size() ? "," : "").append('\n');
            }
            sb.append("  ]\n");
            sb.append("}");
            return sb.toString();
        }
    }

    /**
     * 1.3.0: Immutable frozen export snapshot created the moment the export preview opens.
     * Subsequent station switches, refreshes, or replay progress cannot alter what gets exported;
     * only the user's manual label is applied on copy/save.
     */
    public static final class Snapshot {
        private final ExportSample base;

        private Snapshot(ExportSample base) {
            this.base = base;
        }

        public ExportSample build(String userLabel) {
            if (base == null) return null;
            String cleanLabel = sanitizeText(userLabel == null ? "" : userLabel.trim());
            return new ExportSample(
                    base.schemaVersion, base.ruleVersion, base.appVersion, base.mode, base.rat,
                    base.relativeDurationMs, base.anonymousCellRef,
                    base.lteEarfcn, base.nrArfcn, base.nrServingBand,
                    base.pciShift, base.transformedLtePci, base.transformedNrPci,
                    base.lteVendor, base.nrVendor, base.confidence, base.completeness,
                    base.conflictSummary, base.tddSlot, base.explicitFdd,
                    base.shared, base.dss, base.scellDss, base.hsr, base.dl1024Qam, base.redCap,
                    cleanLabel, base.privacyNotice, base.facts);
        }
    }

    public static Snapshot freeze(ResultSnapshot snap, CellContext ctx, String rat,
                                  String appVersion, boolean isReplay,
                                  long relativeDurationMs, int pciShift) {
        return freeze(snap, ctx, rat, appVersion, isReplay, relativeDurationMs, pciShift, false);
    }

    public static Snapshot freeze(ResultSnapshot snap, CellContext ctx, String rat,
                                  String appVersion, boolean isReplay,
                                  long relativeDurationMs, int pciShift, boolean hideNrVendor) {
        ExportSample built = buildSample(snap, ctx, rat, appVersion, isReplay,
                relativeDurationMs, "", pciShift);
        if (built == null) return null;
        if (hideNrVendor) {
            built = new ExportSample(
                    built.schemaVersion, built.ruleVersion, built.appVersion, built.mode, built.rat,
                    built.relativeDurationMs, built.anonymousCellRef,
                    built.lteEarfcn, built.nrArfcn, built.nrServingBand,
                    built.pciShift, built.transformedLtePci, built.transformedNrPci,
                    built.lteVendor, null, "采集中", built.completeness,
                    null, built.tddSlot, built.explicitFdd,
                    built.shared, built.dss, built.scellDss, built.hsr, built.dl1024Qam, built.redCap,
                    built.userLabel, built.privacyNotice, Collections.<ExportRuleFact>emptyList());
        }
        return new Snapshot(built);
    }

    private SampleExporter() {}

    public static ExportSample buildSample(ResultSnapshot snap, CellContext ctx, String rat,
                                           String appVersion, boolean isReplay,
                                           long relativeDurationMs, String userLabel, int pciShift) {
        if (snap == null) return null;
        int shift = pciShift == 0 ? 0 : Math.abs(pciShift) % 997;

        Integer rawNrPci = ctx != null ? ctx.nrPci : null;
        Integer rawLtePci = ctx != null ? ctx.ltePci : null;
        Integer txNrPci = rawNrPci != null && BandUtils.isValidNrPci(rawNrPci)
                ? (rawNrPci + shift) % 1008 : null;
        Integer txLtePci = rawLtePci != null && BandUtils.isValidLtePci(rawLtePci)
                ? (rawLtePci + shift) % 504 : null;

        // Normalize message keys to relative non-identifying offsets
        long minKey = Long.MAX_VALUE;
        for (VendorScore vs : snap.nrScoreBreakdown.candidates) {
            for (EvidenceItem item : vs.items) {
                if (item.msgKey >= 0 && item.msgKey < minKey) minKey = item.msgKey;
            }
        }

        List<ExportRuleFact> facts = new ArrayList<>();
        for (VendorScore vs : snap.nrScoreBreakdown.candidates) {
            for (EvidenceItem item : vs.items) {
                long relKey = (item.msgKey >= 0 && minKey != Long.MAX_VALUE) ? (item.msgKey - minKey) : -1L;
                String sanSummary = transformPciInText(sanitizeText(item.summary), rawNrPci, txNrPci, item.cellRole, snap.cellRoles, shift);
                String sanVals = transformPciInText(sanitizeText(item.fieldValues), rawNrPci, txNrPci, item.cellRole, snap.cellRoles, shift);
                String sanNote = sanitizeText(item.noteOrSuppression);
                boolean isStrongOverride = item.rawHalfPoints >= 10 && VendorRules.get(item.ruleId) != null
                        && (!VendorRules.get(item.ruleId).isStrong);
                facts.add(new ExportRuleFact(
                        item.ruleId, item.group, item.rawHalfPoints, isStrongOverride,
                        sanSummary, sanVals, item.msgType, item.direction, relKey,
                        item.cellRole, sanitizeText(item.bwpScope), item.effectiveHalfPoints, sanNote));
            }
        }

        String sanScellDss = snap.scellDss;
        if (sanScellDss != null && shift != 0) {
            for (CellRoleEntry cr : snap.cellRoles) {
                if (cr.role == CellRole.SCELL && cr.pci != null) {
                    int txSc = (cr.pci + shift) % 1008;
                    sanScellDss = sanScellDss.replace("SCell(" + cr.pci + ")", "SCell(" + txSc + ")");
                }
            }
        }

        return new ExportSample(
                SCHEMA_VERSION,
                snap.nrScoreBreakdown.ruleVersion,
                appVersion == null ? "1.3.0" : appVersion,
                isReplay ? "replay" : "live",
                rat == null ? "" : rat,
                Math.max(0L, relativeDurationMs),
                "cell_1",
                ctx != null ? ctx.lteEarfcn : null,
                ctx != null ? ctx.nrArfcn : null,
                snap.nrServingBand,
                shift,
                txLtePci,
                txNrPci,
                snap.lteVendor,
                snap.nrVendor,
                snap.confidenceLevel.label,
                snap.completenessState.label,
                sanitizeText(snap.conflictSummary),
                snap.tddSlot,
                snap.explicitFdd,
                snap.shared,
                snap.dss,
                sanScellDss,
                snap.hsr,
                snap.dl1024Qam,
                snap.redCap,
                sanitizeText(userLabel),
                PRIVACY_NOTICE,
                facts);
    }

    public static String sanitizeText(String raw) {
        if (raw == null || raw.isEmpty()) return raw;
        String s = P_SENSITIVE_KV.matcher(raw).replaceAll("$1=[REDACTED]");
        s = P_GLOBAL_CELL_KV.matcher(s).replaceAll("$1=[REDACTED_CELL_ID]");
        s = P_WIN_PATH.matcher(s).replaceAll("[REDACTED_PATH]");
        s = P_UNIX_PATH.matcher(s).replaceAll("[REDACTED_PATH]");
        s = P_COORDS.matcher(s).replaceAll("[REDACTED_LOCATION]");
        s = P_LONG_ID.matcher(s).replaceAll("[REDACTED_ID]");
        return s;
    }

    private static String transformPciInText(String text, Integer origPci, Integer txPci, CellRole role,
                                             List<CellRoleEntry> roles, int shift) {
        if (text == null || shift == 0) return text;
        String s = text;
        if (role == CellRole.SCELL) {
            for (CellRoleEntry cr : roles) {
                if (cr.role == CellRole.SCELL && cr.pci != null) {
                    int scOrig = cr.pci;
                    int scTx = (scOrig + shift) % 1008;
                    s = s.replace("SCell PCI+1008 (" + (scOrig + 1008) + ")", "SCell PCI+1008 (" + (scTx + 1008) + ")");
                    s = s.replace("SCell PCI (" + scOrig + ")", "SCell PCI (" + scTx + ")");
                    s = s.replace("scellPci=" + scOrig, "scellPci=" + scTx);
                    s = s.replace("scram=" + (scOrig + 1008), "scram=" + (scTx + 1008));
                    s = s.replace("scram=" + scOrig, "scram=" + scTx);
                }
            }
            return s;
        }
        if (origPci != null && txPci != null) {
            s = s.replace("PCI=" + origPci, "PCI=" + txPci);
            s = s.replace("pdcch-DMRS-ScramblingID=" + (origPci + 1008), "pdcch-DMRS-ScramblingID=" + (txPci + 1008));
            s = s.replace("pdcch-DMRS-ScramblingID=" + origPci, "pdcch-DMRS-ScramblingID=" + txPci);
            s = s.replace("=PCI+1008 (" + (origPci + 1008) + ")", "=PCI+1008 (" + (txPci + 1008) + ")");
            s = s.replace("=PCI (" + origPci + ")", "=PCI (" + txPci + ")");
        }
        return s;
    }

    /**
     * Parses a previously exported JSON sample using pure-Java parsing.
     */
    @SuppressWarnings("unchecked")
    public static ExportSample fromJson(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        Object rootObj = UpdateChecker.parseJsonForInternal(json);
        if (!(rootObj instanceof Map)) return null;
        Map<?, ?> m = (Map<?, ?>) rootObj;

        List<ExportRuleFact> facts = new ArrayList<>();
        Object factsObj = m.get("facts");
        if (factsObj instanceof List) {
            for (Object itemObj : (List<?>) factsObj) {
                if (!(itemObj instanceof Map)) continue;
                Map<?, ?> f = (Map<?, ?>) itemObj;
                Direction dir = Direction.UNKNOWN;
                String dirStr = str(f.get("direction"));
                if (dirStr != null) {
                    try { dir = Direction.valueOf(dirStr); } catch (IllegalArgumentException ignored) {}
                }
                CellRole role = CellRole.UNKNOWN;
                String roleStr = str(f.get("cellRole"));
                if (roleStr != null) {
                    try { role = CellRole.valueOf(roleStr); } catch (IllegalArgumentException ignored) {}
                }
                facts.add(new ExportRuleFact(
                        str(f.get("ruleId")),
                        str(f.get("group")),
                        intVal(f.get("customHalfPoints"), 0),
                        Boolean.TRUE.equals(f.get("customStrong")),
                        str(f.get("summary")),
                        str(f.get("fieldValues")),
                        str(f.get("msgType")),
                        dir,
                        longVal(f.get("relativeKey"), -1L),
                        role,
                        str(f.get("bwpScope")),
                        intVal(f.get("effectiveHalfPoints"), 0),
                        str(f.get("note"))));
            }
        }

        return new ExportSample(
                str(m.get("schemaVersion")),
                str(m.get("ruleVersion")),
                str(m.get("appVersion")),
                str(m.get("mode")),
                str(m.get("rat")),
                longVal(m.get("relativeDurationMs"), 0L),
                str(m.get("anonymousCellRef")),
                optInt(m.get("lteEarfcn")),
                optInt(m.get("nrArfcn")),
                optInt(m.get("nrServingBand")),
                intVal(m.get("pciShift"), 0),
                optInt(m.get("transformedLtePci")),
                optInt(m.get("transformedNrPci")),
                str(m.get("lteVendor")),
                str(m.get("nrVendor")),
                str(m.get("confidence")),
                str(m.get("completeness")),
                str(m.get("conflictSummary")),
                str(m.get("tddSlot")),
                Boolean.TRUE.equals(m.get("explicitFdd")),
                str(m.get("shared")),
                str(m.get("dss")),
                str(m.get("scellDss")),
                str(m.get("hsr")),
                str(m.get("dl1024Qam")),
                str(m.get("redCap")),
                str(m.get("userLabel")),
                str(m.get("privacyNotice")),
                facts);
    }

    /**
     * Re-evaluates a deserialized {@link ExportSample} through {@link ScoringEngine} to prove
     * exported rules and parameters reproduce identical vendor, confidence, and conflict outputs.
     */
    public static ScoreBreakdown reEvaluate(ExportSample sample) {
        if (sample == null || sample.facts.isEmpty()) {
            return ScoreBreakdown.empty(VendorRules.RULE_VERSION);
        }
        List<CandidateHit> hits = new ArrayList<>();
        for (ExportRuleFact f : sample.facts) {
            boolean suppressed = (f.effectiveHalfPoints == 0 && f.note != null && !f.note.isEmpty());
            hits.add(new CandidateHit(
                    f.ruleId, f.customHalfPoints, f.customStrong,
                    f.summary, f.fieldValues, f.msgType,
                    f.direction, f.relativeKey, f.cellRole, f.bwpScope,
                    suppressed, f.note));
        }
        return ScoringEngine.evaluate(hits);
    }

    private static void kv(StringBuilder sb, String k, String v, boolean comma) {
        sb.append("  ").append(jsonStr(k)).append(": ").append(v == null ? "null" : jsonStr(v))
                .append(comma ? ",\n" : "\n");
    }

    private static void kvNum(StringBuilder sb, String k, long v, boolean comma) {
        sb.append("  ").append(jsonStr(k)).append(": ").append(v).append(comma ? ",\n" : "\n");
    }

    private static void kvOptInt(StringBuilder sb, String k, Integer v, boolean comma) {
        sb.append("  ").append(jsonStr(k)).append(": ").append(v == null ? "null" : v)
                .append(comma ? ",\n" : "\n");
    }

    private static void kvBool(StringBuilder sb, String k, boolean v, boolean comma) {
        sb.append("  ").append(jsonStr(k)).append(": ").append(v).append(comma ? ",\n" : "\n");
    }

    private static String jsonStr(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(s.length() + 4);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static String str(Object o) {
        return o instanceof String ? (String) o : null;
    }

    private static int intVal(Object o, int fb) {
        return o instanceof Number ? ((Number) o).intValue() : fb;
    }

    private static long longVal(Object o, long fb) {
        return o instanceof Number ? ((Number) o).longValue() : fb;
    }

    private static Integer optInt(Object o) {
        return o instanceof Number ? ((Number) o).intValue() : null;
    }
}
