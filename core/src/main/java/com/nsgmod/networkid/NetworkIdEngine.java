package com.nsgmod.networkid;

import com.nsgmod.networkid.SignalingParser.HsrStatus;
import com.nsgmod.networkid.SignalingParser.MessageKind;
import com.nsgmod.networkid.SignalingParser.ParsedSignaling;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java correlation and identification engine for domestic mobile networks.
 *
 * <p>Accumulates parsed signaling clues per serving cell (isolated by RAT + PLMN + ARFCN + PCI),
 * cross-checks 4G/5G vendor signatures (strictly excluding SRS and UL Tx Switch capability
 * inquiries), resolves 5G features and domestic roaming PLMNs, and outputs concise result-only
 * summaries. The optional details dialog lists the supporting evidence.
 */
public final class NetworkIdEngine {

    private static final int MAX_CELL_ENTRIES = 64;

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

        public CellContext(String plmn, Integer lteEarfcn, Integer ltePci,
                           Integer nrArfcn, Integer nrPci) {
            this(plmn, lteEarfcn, ltePci, nrArfcn, nrPci, null, null);
        }

        public CellContext(String plmn, Integer lteEarfcn, Integer ltePci,
                           Integer nrArfcn, Integer nrPci,
                           Long lteEci, String headerCellId) {
            this.plmn = plmn;
            this.lteEarfcn = lteEarfcn;
            this.ltePci = ltePci;
            this.nrArfcn = nrArfcn;
            this.nrPci = nrPci;
            this.lteEci = lteEci;
            this.headerCellId = headerCellId;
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
        public boolean hasNrSib1;
        public boolean hasNrAttachSignal;
        public boolean hasNrRrcResume;
        public boolean hasNrRrcReconfig;
        public boolean hasTruncatedNrSignaling;
        public int nrReconfigCount;
        public List<String> broadcastPlmns = new ArrayList<>();
        public List<String> lteEvidence = new ArrayList<>();
        public List<String> nrEvidence = new ArrayList<>();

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
                if (dss != null) {
                    parts.add("是".equals(dss) ? "DSS"
                            : ("疑似".equals(dss) ? "疑似DSS" : ("DSS:" + dss)));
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
            boolean isLteOnly = isLteMode(rat);
            boolean isNrSa = isNrSaMode(rat);

            List<String> lines = new ArrayList<>();
            if (!isNrSa && lteVendor != null) {
                lines.add("4G设备商：" + lteVendor);
            }
            if (!isLteOnly) {
                if (hideNrVendor && nrVendorPlaceholder != null) {
                    lines.add("5G设备商：" + nrVendorPlaceholder);
                    if (nrVendorDetailNote != null) lines.add(nrVendorDetailNote);
                } else if (!hideNrVendor) {
                    if (nrVendor != null) {
                        lines.add("5G设备商：" + (nrVendorSuffix != null ? (nrVendor + nrVendorSuffix) : nrVendor));
                        if (nrVendorDetailNote != null) lines.add(nrVendorDetailNote);
                    } else if (nrVendorPlaceholder != null) {
                        lines.add("5G设备商：" + nrVendorPlaceholder);
                        if (nrVendorDetailNote != null) lines.add(nrVendorDetailNote);
                    }
                }
            }
            if (shared != null) lines.add("是否共享：" + shared);
            if (!broadcastPlmns.isEmpty()) {
                StringBuilder pl = new StringBuilder();
                for (int i = 0; i < broadcastPlmns.size(); i++) {
                    if (i > 0) pl.append(", ");
                    pl.append(broadcastPlmns.get(i));
                }
                lines.add("广播PLMN：" + pl);
            }
            if (!isLteOnly) {
                if (tddSlot != null) {
                    lines.add("上下行配比：" + tddSlot
                            + (tddSlotDetail != null ? (" (" + tddSlotDetail + ")") : ""));
                } else if (explicitFdd) {
                    lines.add("双工制式：FDD");
                }
                if (dl1024Qam != null) lines.add("下行1024QAM：" + dl1024Qam);
                if (hsr != null) lines.add("高铁专网：" + hsr);
                if (dss != null) lines.add("DSS：" + dss);
            }
            if (roamingFull != null) {
                lines.add("异网漫游：" + roamingFull);
            }
            if (!isNrSa && lteVendor != null && !lteEvidence.isEmpty()) {
                lines.add("");
                lines.add("4G识别依据：");
                for (String ev : lteEvidence) lines.add(" · " + ev);
            }
            if (!isLteOnly && !hideNrVendor && nrVendor != null && !nrEvidence.isEmpty()) {
                lines.add("");
                lines.add("5G识别依据：");
                for (String ev : nrEvidence) lines.add(" · " + ev);
            }
            return lines;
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

    private static final class CellRecord {
        // Cell identity & chronological tracking (prevents PCI collision & stale overwrite)
        String cellId;
        long lastCellIdMsgKey = -1L;
        long lastPlmnMsgKey = -1L;
        long lastTddMsgKey = -1L;
        long lastSib1ConfigMsgKey = -1L;
        long lastLteVendorMsgKey = -1L;

        // LTE fields
        String lteVendor;
        List<String> plmns = new ArrayList<>();
        int[] lteDeltaF;
        boolean lteMbsfnPresent;

        List<String> nrPlmns = new ArrayList<>();
        // NR SIB1 / spCellConfigCommon fields
        Integer p0Nominal;
        Integer p0NominalWithGrant;
        Integer msg1FrequencyStart;
        boolean hasSib1Sul;
        boolean hasRanac;
        boolean imsEmergencySupport;
        boolean useFullResumeId;

        // NR UE Capability Enquiry fields (NO SRS / NO UL Tx Switch)
        final Set<Integer> requestedNrBands = new HashSet<>();
        boolean hasMaxCarriersRequested;
        boolean hasSulBandRequest;
        boolean hasEricssonMfbi;
        boolean hasNokiaBandHint;
        boolean hasZteBandHint;
        boolean hasOmitEnDc;
        boolean hasRrcSegAllowed;

        // NR RRC Setup / Reconfig PUCCH & Ericsson dedicated fields
        Integer[] nrPucchDeltaF;
        boolean rrcSetupMissingPucchPowerControl;
        Integer nrPci;
        final Set<Integer> pdcchDmrsScramblingIds = new HashSet<>();
        boolean hasPuschAlpha1;
        boolean hasPuschPartialAlpha;
        boolean hasEricssonSr31;
        boolean hasEricssonPucchSet0;
        boolean hasEricssonPucchSet1;
        boolean hasEricssonPucchSets;
        final Set<Integer> zpCsiRsIds = new HashSet<>();
        boolean hasEricssonZpCsiRs;
        boolean hasEricssonBetaOffsets;
        boolean hasEricssonSrs;
        int ericssonMacMask;
        boolean hasEricssonMac;
        boolean hasCsiAperiodicNoTimeRestr;
        boolean hasCsiNonAperiodic;
        boolean hasEricssonAperiodicCsi;
        boolean hasNrSib1;
        boolean hasNrRrcSetup;
        boolean hasNrRrcResume;
        boolean hasNrUeCapEnquiry;
        boolean hasNrRrcReconfig;
        boolean hasTruncatedNrSignaling;
        final Set<Long> mergedNrReconfigKeys = new HashSet<>();
        int mergedNrReconfigUnkeyedCount;

        // NR 5G features
        HsrStatus hsrStatus = HsrStatus.NONE;
        boolean hsrUnrestricted;
        String tddSlotPattern;
        String tddSlotDetail;
        boolean explicitFdd;
        String redCapStatus;
        Integer ssbBeamCount;
        boolean nrFreqShift7p5;
        boolean nrLteCrsRateMatch;
        boolean dl1024Qam;

        void reset() {
            cellId = null;
            lastCellIdMsgKey = -1L;
            lastPlmnMsgKey = -1L;
            lastTddMsgKey = -1L;
            lastSib1ConfigMsgKey = -1L;
            lastLteVendorMsgKey = -1L;

            lteVendor = null;
            plmns.clear();
            lteDeltaF = null;
            lteMbsfnPresent = false;

            nrPlmns.clear();
            p0Nominal = null;
            p0NominalWithGrant = null;
            msg1FrequencyStart = null;
            hasSib1Sul = false;
            hasRanac = false;
            imsEmergencySupport = false;
            useFullResumeId = false;

            requestedNrBands.clear();
            hasMaxCarriersRequested = false;
            hasSulBandRequest = false;
            hasEricssonMfbi = false;
            hasNokiaBandHint = false;
            hasZteBandHint = false;
            hasOmitEnDc = false;
            hasRrcSegAllowed = false;

            nrPucchDeltaF = null;
            rrcSetupMissingPucchPowerControl = false;
            nrPci = null;
            pdcchDmrsScramblingIds.clear();
            hasPuschAlpha1 = false;
            hasPuschPartialAlpha = false;
            hasEricssonSr31 = false;
            hasEricssonPucchSet0 = false;
            hasEricssonPucchSet1 = false;
            hasEricssonPucchSets = false;
            zpCsiRsIds.clear();
            hasEricssonZpCsiRs = false;
            hasEricssonBetaOffsets = false;
            hasEricssonSrs = false;
            ericssonMacMask = 0;
            hasEricssonMac = false;
            hasCsiAperiodicNoTimeRestr = false;
            hasCsiNonAperiodic = false;
            hasEricssonAperiodicCsi = false;
            hasNrSib1 = false;
            hasNrRrcSetup = false;
            hasNrRrcResume = false;
            hasNrUeCapEnquiry = false;
            hasNrRrcReconfig = false;
            hasTruncatedNrSignaling = false;
            mergedNrReconfigKeys.clear();
            mergedNrReconfigUnkeyedCount = 0;

            hsrStatus = HsrStatus.NONE;
            hsrUnrestricted = false;
            tddSlotPattern = null;
            tddSlotDetail = null;
            explicitFdd = false;
            redCapStatus = null;
            ssbBeamCount = null;
            nrFreqShift7p5 = false;
            nrLteCrsRateMatch = false;
            dl1024Qam = false;
        }

        /**
         * Returns false if this packet belongs to an OLDER base station that collided on
         * the same (ARFCN, PCI) and must be ignored. Resets the record when a NEWER base
         * station with a different cellId reuses this (ARFCN, PCI).
         */
        private boolean checkCellIdFreshness(String incomingCellId, long msgKey) {
            if (incomingCellId == null || incomingCellId.isEmpty()) {
                return true;
            }
            if (this.cellId != null && !this.cellId.equals(incomingCellId)) {
                if (msgKey >= 0 && this.lastCellIdMsgKey >= 0 && msgKey < this.lastCellIdMsgKey) {
                    return false; // stale packet from a previous station reusing same ARFCN+PCI
                }
                reset();
            }
            if (msgKey < 0 || msgKey >= this.lastCellIdMsgKey) {
                this.cellId = incomingCellId;
                if (msgKey >= 0) this.lastCellIdMsgKey = msgKey;
            }
            return true;
        }

        void mergeLte(ParsedSignaling p, long msgKey) {
            if (!checkCellIdFreshness(p.packetCellId, msgKey)) return;

            if (!p.sib1Plmns.isEmpty() && (msgKey < 0 || msgKey >= this.lastPlmnMsgKey || this.plmns.isEmpty())) {
                this.plmns = new ArrayList<>(p.sib1Plmns);
                if (msgKey >= 0) this.lastPlmnMsgKey = msgKey;
            }
            if (p.lteVendor != null && (msgKey < 0 || msgKey >= this.lastLteVendorMsgKey || this.lteVendor == null)) {
                this.lteVendor = p.lteVendor;
                this.lteDeltaF = p.lteDeltaFPucch;
                if (msgKey >= 0) this.lastLteVendorMsgKey = msgKey;
            }
            if (p.lteMbsfnPresent) {
                this.lteMbsfnPresent = true;
            }
        }

        void mergeNr(ParsedSignaling p, long msgKey, Integer nrPci) {
            if (!checkCellIdFreshness(p.packetCellId, msgKey)) return;
            if (nrPci != null) {
                this.nrPci = nrPci;
            }

            if (!p.sib1Plmns.isEmpty() && (msgKey < 0 || msgKey >= this.lastPlmnMsgKey || this.nrPlmns.isEmpty())) {
                this.nrPlmns = new ArrayList<>(p.sib1Plmns);
                if (msgKey >= 0) this.lastPlmnMsgKey = msgKey;
            }

            boolean allowSib1Update = (msgKey < 0 || msgKey >= this.lastSib1ConfigMsgKey);
            if (p.p0Nominal != null && (allowSib1Update || this.p0Nominal == null)) {
                this.p0Nominal = p.p0Nominal;
            }
            if (p.p0NominalWithGrant != null && (allowSib1Update || this.p0NominalWithGrant == null)) {
                this.p0NominalWithGrant = p.p0NominalWithGrant;
            }
            if (p.msg1FrequencyStart != null && (allowSib1Update || this.msg1FrequencyStart == null)) {
                this.msg1FrequencyStart = p.msg1FrequencyStart;
            }
            if (p.hasSib1Sul) this.hasSib1Sul = true;
            if (p.hasRanac) this.hasRanac = true;
            if (p.imsEmergencySupport) this.imsEmergencySupport = true;
            if (p.useFullResumeId) this.useFullResumeId = true;

            if (msgKey >= 0 && allowSib1Update
                    && (p.p0Nominal != null || p.p0NominalWithGrant != null || p.msg1FrequencyStart != null)) {
                this.lastSib1ConfigMsgKey = msgKey;
            }

            if (!p.requestedNrBands.isEmpty()) {
                this.requestedNrBands.addAll(p.requestedNrBands);
                for (Integer band : this.requestedNrBands) {
                    if (band != null) {
                        if (SignalingParser.isSulBand(band)) this.hasSulBandRequest = true;
                        if (band >= 257) this.hasZteBandHint = true;
                    }
                }
                if ((this.requestedNrBands.contains(14) && this.requestedNrBands.contains(28))
                        || (this.requestedNrBands.contains(41) && this.requestedNrBands.contains(90))) {
                    this.hasEricssonMfbi = true;
                }
                if (this.requestedNrBands.contains(26) || this.requestedNrBands.contains(65)) {
                    this.hasNokiaBandHint = true;
                }
                if ((this.requestedNrBands.contains(28) && this.requestedNrBands.contains(41) && this.requestedNrBands.contains(79))
                        || (this.requestedNrBands.contains(1) && this.requestedNrBands.contains(78)
                        && (this.requestedNrBands.contains(5) || this.requestedNrBands.contains(8)))) {
                    this.hasZteBandHint = true;
                }
            }
            if (p.hasMaxCarriersRequested) this.hasMaxCarriersRequested = true;
            if (p.hasSulBandRequest) this.hasSulBandRequest = true;
            if (p.hasEricssonMfbi) this.hasEricssonMfbi = true;
            if (p.hasNokiaBandHint) this.hasNokiaBandHint = true;
            if (p.hasZteBandHint) this.hasZteBandHint = true;
            if (p.hasOmitEnDc) this.hasOmitEnDc = true;
            if (p.hasRrcSegAllowed) this.hasRrcSegAllowed = true;

            if (p.hasAnyNrPucchDeltaF && p.nrPucchDeltaF != null) {
                if (this.nrPucchDeltaF == null) {
                    this.nrPucchDeltaF = new Integer[5];
                }
                for (int i = 0; i < 5; i++) {
                    if (p.nrPucchDeltaF[i] != null) {
                        this.nrPucchDeltaF[i] = p.nrPucchDeltaF[i];
                    }
                }
                this.rrcSetupMissingPucchPowerControl = false;
            } else if (p.rrcSetupMissingPucchPowerControl && this.nrPucchDeltaF == null) {
                this.rrcSetupMissingPucchPowerControl = true;
            }

            if (!p.pdcchDmrsScramblingIds.isEmpty()) {
                this.pdcchDmrsScramblingIds.addAll(p.pdcchDmrsScramblingIds);
            }
            if (p.hasPuschAlpha1) this.hasPuschAlpha1 = true;
            if (p.hasPuschPartialAlpha) this.hasPuschPartialAlpha = true;
            if (p.isNrSib1) this.hasNrSib1 = true;
            if (p.isNrRrcSetup) this.hasNrRrcSetup = true;
            if (p.isNrRrcResume) this.hasNrRrcResume = true;
            if (p.isNrUeCapEnquiry) this.hasNrUeCapEnquiry = true;
            if (p.isNrRrcReconfig) {
                this.hasNrRrcReconfig = true;
                if (msgKey >= 0) {
                    this.mergedNrReconfigKeys.add(msgKey);
                } else {
                    this.mergedNrReconfigUnkeyedCount++;
                }
            }
            if (p.hasEricssonSr31) this.hasEricssonSr31 = true;
            if (p.hasEricssonPucchSet0 || p.hasEricssonPucchSets) this.hasEricssonPucchSet0 = true;
            if (p.hasEricssonPucchSet1 || p.hasEricssonPucchSets) this.hasEricssonPucchSet1 = true;
            if (p.hasEricssonPucchSets) this.hasEricssonPucchSets = true;
            if (!p.zpCsiRsIds.isEmpty()) this.zpCsiRsIds.addAll(p.zpCsiRsIds);
            if (p.hasEricssonZpCsiRs) this.hasEricssonZpCsiRs = true;
            if (p.hasEricssonBetaOffsets) this.hasEricssonBetaOffsets = true;
            if (p.hasEricssonSrs) this.hasEricssonSrs = true;
            if (p.ericssonMacMask != 0) {
                this.ericssonMacMask |= p.ericssonMacMask;
            } else if (p.hasEricssonMac) {
                this.ericssonMacMask |= SignalingParser.MAC_BIT_SR_PROHIBIT_16
                        | SignalingParser.MAC_BIT_RETX_BSR_1280
                        | SignalingParser.MAC_BIT_PHR_PER_100
                        | SignalingParser.MAC_BIT_PHR_PROH_50
                        | SignalingParser.MAC_BIT_PHR_PWR_DB3
                        | SignalingParser.MAC_BIT_PHR_MODE_REAL;
            }
            if (p.hasEricssonMac) this.hasEricssonMac = true;
            if (p.hasCsiAperiodicNoTimeRestr) this.hasCsiAperiodicNoTimeRestr = true;
            if (p.hasCsiNonAperiodic) this.hasCsiNonAperiodic = true;
            if (p.hasEricssonAperiodicCsi) this.hasEricssonAperiodicCsi = true;

            if (p.hsrStatus == HsrStatus.CONFIRMED) {
                this.hsrStatus = HsrStatus.CONFIRMED;
            } else if (p.hsrStatus == HsrStatus.CANDIDATE && this.hsrStatus == HsrStatus.NONE) {
                this.hsrStatus = HsrStatus.CANDIDATE;
            }
            if (p.hsrUnrestricted) this.hsrUnrestricted = true;

            boolean allowTddUpdate = (msgKey < 0 || msgKey >= this.lastTddMsgKey);
            if (p.tddSlotPattern != null && (allowTddUpdate || this.tddSlotPattern == null)) {
                this.tddSlotPattern = p.tddSlotPattern;
                this.tddSlotDetail = p.tddSlotDetail;
                this.explicitFdd = false;
                if (msgKey >= 0) this.lastTddMsgKey = msgKey;
            } else if (p.explicitFdd && allowTddUpdate) {
                this.tddSlotPattern = null;
                this.tddSlotDetail = null;
                this.explicitFdd = true;
                if (msgKey >= 0) this.lastTddMsgKey = msgKey;
            }

            if (p.redCapStatus != null && (allowSib1Update || this.redCapStatus == null)) {
                this.redCapStatus = p.redCapStatus;
            }
            if (p.ssbBeamCount != null && (allowSib1Update || this.ssbBeamCount == null)) {
                this.ssbBeamCount = p.ssbBeamCount;
            }
            if (p.nrFreqShift7p5) this.nrFreqShift7p5 = true;
            if (p.nrLteCrsRateMatch) this.nrLteCrsRateMatch = true;
            if (p.dl1024Qam) this.dl1024Qam = true;
        }
    }

    private final Map<String, CellRecord> lteCells = createLruMap();
    private final Map<String, CellRecord> nrCells = createLruMap();
    private final Map<String, Boolean> lteMbsfnByPlmn = new HashMap<>();

    private static <K, V> Map<K, V> createLruMap() {
        return new LinkedHashMap<K, V>(32, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > MAX_CELL_ENTRIES;
            }
        };
    }

    public synchronized void clear() {
        lteCells.clear();
        nrCells.clear();
        lteMbsfnByPlmn.clear();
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

    public synchronized void ingest(ParsedSignaling parsed, CellContext ctx) {
        ingest(parsed, ctx, -1L);
    }

    public synchronized void ingest(ParsedSignaling parsed, CellContext ctx, long msgKey) {
        if (parsed == null) return;
        if (parsed.isTruncated) {
            recordTruncatedNr(parsed, ctx);
            return;
        }
        if (!parsed.hasAnySignal()) return;

        String normPlmn = ctx != null ? normalizePlmn(ctx.plmn) : "";
        boolean hasPlmns = !parsed.sib1Plmns.isEmpty();
        boolean hasLteData = parsed.kind == MessageKind.LTE_SIB1
                || parsed.kind == MessageKind.LTE_SIB2
                || (hasPlmns && !parsed.isNrPacket)
                || parsed.lteVendor != null
                || parsed.lteMbsfnPresent;
        boolean hasNrData = (hasPlmns && parsed.isNrPacket)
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
                || !parsed.pdcchDmrsScramblingIds.isEmpty()
                || parsed.hasPuschAlpha1
                || parsed.hasPuschPartialAlpha
                || parsed.hasEricssonSr31
                || parsed.hasEricssonPucchSet0
                || parsed.hasEricssonPucchSet1
                || parsed.hasEricssonPucchSets
                || !parsed.zpCsiRsIds.isEmpty()
                || parsed.hasEricssonZpCsiRs
                || parsed.hasEricssonBetaOffsets
                || parsed.hasEricssonSrs
                || parsed.ericssonMacMask != 0
                || parsed.hasEricssonMac
                || parsed.hasCsiAperiodicNoTimeRestr
                || parsed.hasCsiNonAperiodic
                || parsed.hasEricssonAperiodicCsi
                || parsed.hsrStatus != HsrStatus.NONE
                || parsed.hsrUnrestricted
                || parsed.tddSlotPattern != null
                || parsed.explicitFdd
                || parsed.redCapStatus != null
                || parsed.ssbBeamCount != null
                || parsed.nrFreqShift7p5
                || parsed.nrLteCrsRateMatch
                || parsed.dl1024Qam;

        if (hasLteData) {
            String lteKey = buildLteKey(normPlmn,
                    ctx != null ? ctx.lteEarfcn : null,
                    ctx != null ? ctx.ltePci : null);
            CellRecord rec = lteCells.get(lteKey);
            if (rec == null) {
                rec = new CellRecord();
                lteCells.put(lteKey, rec);
            }
            rec.mergeLte(parsed, msgKey);
            if (parsed.lteMbsfnPresent) {
                lteMbsfnByPlmn.put(normPlmn, Boolean.TRUE);
            }
        }

        if (hasNrData) {
            String nrKey = buildNrKey(normPlmn,
                    ctx != null ? ctx.nrArfcn : null,
                    ctx != null ? ctx.nrPci : null);
            CellRecord rec = nrCells.get(nrKey);
            if (rec == null) {
                rec = new CellRecord();
                nrCells.put(nrKey, rec);
            }
            Integer nrPci = parsed.targetNrPci != null
                    ? parsed.targetNrPci
                    : (ctx != null && ctx.nrPci != null ? ctx.nrPci : parsed.packetPci);
            rec.mergeNr(parsed, msgKey, nrPci);
        }
    }

    private void recordTruncatedNr(ParsedSignaling parsed, CellContext ctx) {
        if (parsed.isLtePacket && !parsed.isNrPacket) return;
        if (isLteMode(currentRatHint) || ctx == null) return;
        boolean isNrRat = isNrSaMode(currentRatHint) || isNrNsaMode(currentRatHint);
        if (!parsed.isNrPacket && !isNrRat) return;
        if (ctx.nrArfcn == null && ctx.nrPci == null && !isNrRat) return;
        String nrKey = buildNrKey(normalizePlmn(ctx.plmn), ctx.nrArfcn, ctx.nrPci);
        CellRecord rec = nrCells.get(nrKey);
        if (rec == null) {
            rec = new CellRecord();
            nrCells.put(nrKey, rec);
        }
        rec.hasTruncatedNrSignaling = true;
    }

    private String currentRatHint = "";
    public synchronized void setRatHint(String rat) { currentRatHint = rat == null ? "" : rat; }

    public synchronized ResultSnapshot getResult(CellContext ctx) {
        String rawPlmn = ctx != null ? ctx.plmn : null;
        String normPlmn = normalizePlmn(rawPlmn);
        String roamingShort = lookupRoamingShort(normPlmn);
        String roamingFull = lookupRoamingFull(normPlmn);

        CellRecord lteRec = findLteRecord(normPlmn,
                ctx != null ? ctx.lteEarfcn : null,
                ctx != null ? ctx.ltePci : null);
        CellRecord nrRec = findNrRecord(normPlmn,
                ctx != null ? ctx.nrArfcn : null,
                ctx != null ? ctx.nrPci : null);

        Integer queryNrPci = ctx != null ? ctx.nrPci : null;
        String lteVendor = lteRec != null ? lteRec.lteVendor : null;
        String nrVendor = nrRec != null ? resolveNrVendor(nrRec, queryNrPci) : null;
        String tddSlot = nrRec != null ? nrRec.tddSlotPattern : null;
        String ssbBeams = (nrRec != null && nrRec.ssbBeamCount != null)
                ? (nrRec.ssbBeamCount + "波束")
                : null;
        String redCap = nrRec != null ? nrRec.redCapStatus : null;
        String dl1024Qam = (nrRec != null && nrRec.dl1024Qam) ? "支持" : null;
        String hsr = null;
        if (nrRec != null) {
            if (nrRec.hsrStatus == HsrStatus.CONFIRMED) hsr = "是";
            else if (nrRec.hsrStatus == HsrStatus.CANDIDATE) hsr = "疑似";
        }
        String dss = resolveDss(nrRec, normPlmn);

        ResultSnapshot snap = new ResultSnapshot(lteVendor, nrVendor, tddSlot, ssbBeams,
                redCap, dl1024Qam, hsr, dss, roamingShort, roamingFull);
        if (nrRec != null) {
            snap.tddSlotDetail = nrRec.tddSlotDetail;
            snap.explicitFdd = nrRec.explicitFdd;
            snap.hasNrSib1 = nrRec.hasNrSib1;
            snap.hasNrAttachSignal = nrRec.hasNrRrcSetup || nrRec.hasNrUeCapEnquiry;
            snap.hasNrRrcResume = nrRec.hasNrRrcResume;
            snap.hasNrRrcReconfig = nrRec.hasNrRrcReconfig;
            snap.hasTruncatedNrSignaling = nrRec.hasTruncatedNrSignaling;
            snap.nrReconfigCount = nrRec.mergedNrReconfigKeys.size() + nrRec.mergedNrReconfigUnkeyedCount;
        }

        // Strict RAT isolation: in NR-SA never leak stale LTE cell's sharing/builder info
        List<String> plmnList = null;
        if (isLteMode(currentRatHint)) {
            if (lteRec != null && !lteRec.plmns.isEmpty()) plmnList = lteRec.plmns;
        } else if (isNrSaMode(currentRatHint)) {
            if (nrRec != null && !nrRec.nrPlmns.isEmpty()) plmnList = nrRec.nrPlmns;
        } else {
            if (nrRec != null && !nrRec.nrPlmns.isEmpty()) plmnList = nrRec.nrPlmns;
            else if (lteRec != null && !lteRec.plmns.isEmpty()) plmnList = lteRec.plmns;
        }
        if (plmnList != null && !plmnList.isEmpty()) {
            snap.broadcastPlmns = new ArrayList<>(plmnList);
            Set<String> normPlmns = new HashSet<>();
            boolean hasDomesticPlmn = false;
            for (String pl : plmnList) {
                String norm = normalizePlmn(pl);
                if (!norm.isEmpty()) {
                    normPlmns.add(norm);
                    if (norm.startsWith("460")) {
                        hasDomesticPlmn = true;
                    }
                }
            }
            boolean isShared = (normPlmns.contains("46000") && normPlmns.contains("46015"))
                    || (normPlmns.contains("46011") && normPlmns.contains("46001"));
            if (isShared) {
                snap.shared = "是";
            } else if (hasDomesticPlmn) {
                snap.shared = "否";
            }
        }
        if (lteRec != null && lteVendor != null && lteRec.lteDeltaF != null) {
            int[] f = lteRec.lteDeltaF;
            snap.lteEvidence.add("SIB2 PUCCH功控偏移(Format 1/1b/2/2a/2b) = "
                    + f[0] + "/" + f[1] + "/" + f[2] + "/" + f[3] + "/" + f[4]);
        }
        if (nrRec != null && nrVendor != null) {
            snap.nrEvidence.addAll(buildNrEvidence(nrRec, nrVendor, queryNrPci));
        }
        return snap;
    }

    private CellRecord findLteRecord(String normPlmn, Integer earfcn, Integer pci) {
        if (earfcn != null && pci != null) {
            return lteCells.get(buildLteKey(normPlmn, earfcn, pci));
        }
        CellRecord rec = lteCells.get(buildLteKey(normPlmn, null, null));
        if (rec == null && !normPlmn.isEmpty()) {
            rec = lteCells.get(buildLteKey("", null, null));
        }
        return rec;
    }

    private CellRecord findNrRecord(String normPlmn, Integer nrArfcn, Integer pci) {
        if (nrArfcn != null && pci != null) {
            return nrCells.get(buildNrKey(normPlmn, nrArfcn, pci));
        }
        CellRecord rec = nrCells.get(buildNrKey(normPlmn, null, null));
        if (rec == null && !normPlmn.isEmpty()) {
            rec = nrCells.get(buildNrKey("", null, null));
        }
        return rec;
    }

    /**
     * Keys physical cells by RAT + ARFCN + PCI (without PLMN), so MOCN shared towers
     * (e.g. 46011+46001 or 46000+46015), multi-MNC operators, and domestic roaming PLMNs
     * always share one unified physical cell record across SIB1 and RRC messages.
     */
    private static String buildLteKey(String normPlmn, Integer earfcn, Integer pci) {
        if (earfcn != null && pci != null) {
            return "LTE:" + earfcn + ":" + pci;
        }
        return normPlmn.isEmpty() ? "LTE:ACTIVE" : ("LTE:ACTIVE:" + normPlmn);
    }

    static String nrCellKey(CellContext ctx) {
        if (ctx == null || ctx.nrPci == null) return null;
        return ctx.nrArfcn != null ? ("NR:" + ctx.nrArfcn + ":" + ctx.nrPci) : ("NR:PCI:" + ctx.nrPci);
    }

    private static String buildNrKey(String normPlmn, Integer nrArfcn, Integer pci) {
        if (nrArfcn != null && pci != null) {
            return "NR:" + nrArfcn + ":" + pci;
        }
        return normPlmn.isEmpty() ? "NR:ACTIVE" : ("NR:ACTIVE:" + normPlmn);
    }

    private String resolveDss(CellRecord nrRec, String normPlmn) {
        if (nrRec == null) return null;
        if (nrRec.nrLteCrsRateMatch) return "是";
        if (nrRec.nrFreqShift7p5) {
            if (Boolean.TRUE.equals(lteMbsfnByPlmn.get(normPlmn))) {
                return "是";
            }
            if (normPlmn.isEmpty() && lteMbsfnByPlmn.containsValue(Boolean.TRUE)) {
                return "是";
            }
            if (!normPlmn.isEmpty() && Boolean.TRUE.equals(lteMbsfnByPlmn.get(""))) {
                return "是";
            }
            return "疑似";
        }
        return null;
    }

    /**
     * Cross-checks accumulated 5G NR signaling clues across SIB1, UE Capability Enquiry,
     * and RRC Setup. Strictly ignores SRS and UL Tx Switch inquiries.
     */
    private static String resolveNrVendor(CellRecord r, Integer queryNrPci) {
        int huawei = 0;
        int zte = 0;
        int ericsson = 0;
        int datang = 0;
        int nokia = 0;

        // 1. Huawei scoring
        boolean hwSul = hasHuaweiSulBandRequest(r);
        if (r.hasMaxCarriersRequested && hwSul) {
            huawei += 5;
        }
        if (r.hasSib1Sul) {
            huawei += 3;
        }
        if (hasNrPucch(r.nrPucchDeltaF, 2, 1) && hasNrPucch(r.nrPucchDeltaF, 3, 3)) {
            huawei += 4;
        }
        if (isHuaweiP0(r)) {
            huawei += 2;
        }
        if (inSet(r.msg1FrequencyStart, 8, 11, 13)) {
            huawei += 1;
        }

        // 2. Datang (CICT) scoring
        if (r.imsEmergencySupport && r.hasMaxCarriersRequested && !r.hasSulBandRequest && !r.hasSib1Sul) {
            datang += 5;
        } else if (r.imsEmergencySupport && !r.hasSulBandRequest && !r.hasSib1Sul) {
            datang += 1;
        }
        if (r.useFullResumeId && !r.hasSulBandRequest && !r.hasSib1Sul) {
            datang += 4;
        }
        if (isDatangPucch(r.nrPucchDeltaF)) {
            datang += 4;
        }
        if (eq(r.p0Nominal, -100) && eq(r.p0NominalWithGrant, -74)) {
            datang += 2;
        }

        // 3. ZTE scoring (STRICTLY NO SRS / NO UL Tx Switch)
        if (isZteP0Pair(r.p0Nominal, r.p0NominalWithGrant)) {
            zte += 4;
        }
        if (isZtePucch(r.nrPucchDeltaF)) {
            zte += 5;
        }
        if (inSet(r.msg1FrequencyStart, 1, 2, 4)) {
            zte += 2;
        }
        if (r.hasRanac) {
            zte += 1;
        }
        if (isZteBandHintEffective(r)) {
            zte += 1;
        }
        if (isZteN95N98OnlySul(r)) {
            zte += 3;
        }

        // 4. Ericsson scoring
        if (hasEricssonPdcchScrambling(r, queryNrPci)) {
            ericsson += 8;
        }
        if (r.hasEricssonMfbi) {
            ericsson += 5;
        }
        if (r.hasOmitEnDc) {
            ericsson += 3;
        }
        if (r.rrcSetupMissingPucchPowerControl) {
            ericsson += 3;
        }
        if (isEricssonAlpha1(r)) {
            if (isEricssonLowPuschP0(r)) {
                ericsson += 2;
            } else if (r.p0NominalWithGrant == null) {
                ericsson += 1;
            }
        }
        if (r.hasEricssonSr31) {
            ericsson += 2;
        }
        if (hasEricssonPucchSets(r)) {
            ericsson += 2;
        }
        if (hasEricssonZpCsiRs(r)) {
            ericsson += 2;
        }
        if (r.hasEricssonBetaOffsets) {
            ericsson += 2;
        }
        if (r.hasEricssonSrs) {
            ericsson += 2;
        }
        if (hasEricssonMac(r)) {
            ericsson += 2;
        }
        if (r.hasRrcSegAllowed) {
            ericsson += 1;
        }
        if (r.ssbBeamCount != null && r.ssbBeamCount == 1) {
            ericsson += 1;
        }
        if (hasEricssonAperiodicCsi(r) && ericsson > 0) {
            ericsson += 1;
        }

        // 5. Nokia scoring
        if (eq(r.p0Nominal, -110) && eq(r.p0NominalWithGrant, -100)) {
            nokia += 5;
        }
        if (isNokiaBandHintEffective(r)) {
            nokia += 1;
        }
        if (r.hasRrcSegAllowed) {
            nokia += 1;
        }

        // Shared p0=-100/-74 tie between Huawei & Datang (survives 1-point noise like single-beam)
        if (huawei > 0 && huawei == datang
                && huawei > zte && huawei > ericsson && huawei > nokia) {
            return "华为/大唐";
        }

        String[] names = {"华为", "中兴", "爱立信", "大唐", "诺基亚"};
        int[] scores = {huawei, zte, ericsson, datang, nokia};

        int bestIdx = -1;
        int bestScore = 0;
        int secondScore = 0;
        for (int i = 0; i < scores.length; i++) {
            int sc = scores[i];
            if (sc > bestScore) {
                secondScore = bestScore;
                bestScore = sc;
                bestIdx = i;
            } else if (sc > secondScore) {
                secondScore = sc;
            }
        }

        if (bestIdx < 0) return null;
        if (bestScore >= 3 && (bestScore - secondScore) >= 2) {
            return names[bestIdx];
        }
        if (bestScore >= 1 && bestScore > secondScore) {
            return "疑似" + names[bestIdx];
        }
        return null;
    }

    private static List<String> buildNrEvidence(CellRecord r, String vendor, Integer queryNrPci) {
        List<String> out = new ArrayList<>();
        boolean hw = vendor.contains("华为");
        boolean dt = vendor.contains("大唐");
        boolean zte = vendor.contains("中兴");
        boolean ericsson = vendor.contains("爱立信");
        boolean nokia = vendor.contains("诺基亚");
        boolean hwSul = hasHuaweiSulBandRequest(r);
        if (hw) {
            if (r.hasMaxCarriersRequested && hwSul) out.add("能力查询含最大载波数 + SUL频段(n80/n81/n83等)");
            if (r.hasSib1Sul) out.add("SIB1配置了SUL");
            if (hasNrPucch(r.nrPucchDeltaF, 2, 1) && hasNrPucch(r.nrPucchDeltaF, 3, 3)) out.add("RRC Setup PUCCH偏移 f2=1, f3=3");
            if (isHuaweiP0(r)) {
                out.add(r.p0Nominal != null
                        ? "p0-nominal=-100, p0-WithGrant=-74"
                        : "p0-WithGrant=-74");
            }
            if (inSet(r.msg1FrequencyStart, 8, 11, 13)) out.add("msg1-FrequencyStart=" + r.msg1FrequencyStart);
        }
        if (dt) {
            if (r.imsEmergencySupport && !r.hasSulBandRequest && !r.hasSib1Sul) out.add("SIB1 ims-EmergencySupport=true");
            if (r.useFullResumeId && !r.hasSulBandRequest && !r.hasSib1Sul) out.add("SIB1 useFullResumeID=true");
            if (r.hasMaxCarriersRequested && !r.hasSulBandRequest) out.add("能力查询含最大载波数且无SUL频段");
            if (isDatangPucch(r.nrPucchDeltaF)) out.add("RRC Setup PUCCH偏移 f3=6, 其余为0");
            if (eq(r.p0Nominal, -100) && eq(r.p0NominalWithGrant, -74)) out.add("p0=-100/-74");
        }
        if (zte) {
            if (isZteP0Pair(r.p0Nominal, r.p0NominalWithGrant)) out.add("p0=" + r.p0Nominal + "/" + r.p0NominalWithGrant);
            if (isZtePucch(r.nrPucchDeltaF)) out.add("RRC Setup PUCCH偏移 f1=-6, f2=7");
            if (inSet(r.msg1FrequencyStart, 1, 2, 4)) out.add("msg1-FrequencyStart=" + r.msg1FrequencyStart);
            if (r.hasRanac) out.add("SIB1含ranac");
            if (isZteBandHintEffective(r)) out.add(formatZteBandEvidence(r.requestedNrBands));
            if (isZteN95N98OnlySul(r)) out.add("能力查询SUL仅含n95+n98");
        }
        if (ericsson) {
            if (hasEricssonPdcchScrambling(r, queryNrPci)) {
                Integer pci = queryNrPci != null ? queryNrPci : r.nrPci;
                out.add("PDCCH扰码=PCI+1008 (" + (pci + 1008) + ")");
            }
            if (r.hasEricssonMfbi) out.add("能力查询含MFBI频段(n14+n28 / n41+n90)");
            if (r.hasOmitEnDc) out.add("能力查询 omitEN-DC=true");
            if (r.rrcSetupMissingPucchPowerControl) out.add("RRC Setup无PUCCH功控配置");
            if (isEricssonAlpha1(r)) {
                if (isEricssonLowPuschP0(r)) {
                    out.add("PUSCH完全补偿路损(alpha1, p0=" + r.p0NominalWithGrant + ")");
                } else if (r.p0NominalWithGrant == null) {
                    out.add("PUSCH完全补偿路损(alpha1)");
                }
            }
            if (r.hasEricssonSr31) out.add("SR使用PUCCH资源31");
            if (hasEricssonPucchSets(r)) out.add("PUCCH资源集(集0=0-7, 集1=8-9)");
            if (hasEricssonZpCsiRs(r)) out.add("ZP-CSI-RS编号(12/13/16-23)");
            if (r.hasEricssonBetaOffsets) out.add("Beta偏移(8/10/7)");
            if (r.hasEricssonSrs) out.add("SRS配置(comb2/位置4/seqId 0)");
            if (hasEricssonMac(r)) out.add("MAC参数组合(ms16/sf1280/sf100/sf50/dB3/real)");
            if (r.hasRrcSegAllowed) out.add("能力查询允许RRC分段");
            if (r.ssbBeamCount != null && r.ssbBeamCount == 1) out.add("SSB仅单波束");
            if (hasEricssonAperiodicCsi(r)) out.add("仅非周期CSI且未开timeRestriction");
        }
        if (nokia) {
            if (eq(r.p0Nominal, -110) && eq(r.p0NominalWithGrant, -100)) out.add("p0=-110/-100");
            if (isNokiaBandHintEffective(r)) out.add("能力查询含n26/n65");
            if (r.hasRrcSegAllowed) out.add("能力查询允许RRC分段");
        }
        return out;
    }

    private static boolean hasEricssonPucchSets(CellRecord r) {
        return (r.hasEricssonPucchSet0 && r.hasEricssonPucchSet1) || r.hasEricssonPucchSets;
    }

    private static boolean hasEricssonZpCsiRs(CellRecord r) {
        return SignalingParser.isEricssonZpCsiRsSet(r.zpCsiRsIds) || r.hasEricssonZpCsiRs;
    }

    private static boolean hasEricssonMac(CellRecord r) {
        return SignalingParser.isEricssonMacMask(r.ericssonMacMask) || r.hasEricssonMac;
    }

    private static boolean hasEricssonAperiodicCsi(CellRecord r) {
        return r.hasCsiAperiodicNoTimeRestr ? !r.hasCsiNonAperiodic : r.hasEricssonAperiodicCsi;
    }

    private static boolean hasEricssonPdcchScrambling(CellRecord r, Integer queryNrPci) {
        Integer pci = queryNrPci != null ? queryNrPci : r.nrPci;
        return pci != null && pci >= 0 && pci <= 1007
                && r.pdcchDmrsScramblingIds.contains(pci + 1008);
    }

    private static boolean isEricssonAlpha1(CellRecord r) {
        return r.hasPuschAlpha1 && !r.hasPuschPartialAlpha;
    }

    private static boolean isEricssonLowPuschP0(CellRecord r) {
        return r.p0NominalWithGrant != null
                && r.p0NominalWithGrant >= -104
                && r.p0NominalWithGrant <= -92
                && !isZteP0Pair(r.p0Nominal, r.p0NominalWithGrant);
    }

    private static boolean isHuaweiP0(CellRecord r) {
        return eq(r.p0NominalWithGrant, -74)
                && (r.p0Nominal == null || eq(r.p0Nominal, -100));
    }

    private static boolean hasHuaweiSulBandRequest(CellRecord r) {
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

    private static boolean isZteN95N98OnlySul(CellRecord r) {
        if (!r.requestedNrBands.contains(95) || !r.requestedNrBands.contains(98)) {
            return false;
        }
        for (Integer band : r.requestedNrBands) {
            if (band != null && SignalingParser.isSulBand(band) && band != 95 && band != 98) {
                return false;
            }
        }
        return true;
    }

    private static boolean isNokiaBandHintEffective(CellRecord r) {
        if (!r.hasNokiaBandHint) return false;
        // ZTE Unicom (e.g. n1+n5+n8+n26+n28+n78) includes n26 alongside n8 without n65.
        if (r.hasZteBandHint && !r.requestedNrBands.contains(65) && r.requestedNrBands.contains(8)) {
            return false;
        }
        return true;
    }

    private static boolean isZteBandHintEffective(CellRecord r) {
        return r.hasZteBandHint
                && !hasHuaweiSulBandRequest(r)
                && !r.hasEricssonMfbi
                && !r.hasOmitEnDc
                && !r.hasMaxCarriersRequested
                && !isNokiaBandHintEffective(r);
    }

    private static String formatZteBandEvidence(Set<Integer> bands) {
        List<String> parts = new ArrayList<>();
        if (bands.contains(1) && bands.contains(78) && (bands.contains(5) || bands.contains(8))) {
            if (bands.contains(5) && bands.contains(8)) {
                parts.add("n1+n5+n8+n78");
            } else if (bands.contains(5)) {
                parts.add("n1+n5+n78");
            } else {
                parts.add("n1+n8+n78");
            }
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
        if (parts.isEmpty()) {
            return "能力查询频段组合(n1/n5/n8/n78 / n28/n41/n79)";
        }
        StringBuilder sb = new StringBuilder("能力查询频段组合(");
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(" / ");
            sb.append(parts.get(i));
        }
        sb.append(')');
        return sb.toString();
    }

    private static boolean isZteP0Pair(Integer a, Integer b) {
        if (a == null || b == null) return false;
        return (a == -76 && (b == -96 || b == -100 || b == -104))
                || (b == -76 && (a == -96 || a == -100 || a == -104));
    }

    private static boolean isZtePucch(Integer[] f) {
        if (f == null) return false;
        boolean exactAll = eq(f[0], 0) && eq(f[1], -6) && eq(f[2], 7) && eq(f[3], 0) && eq(f[4], 0);
        boolean keyPair = eq(f[1], -6) && eq(f[2], 7);
        return exactAll || keyPair;
    }

    private static boolean isDatangPucch(Integer[] f) {
        if (f == null || !eq(f[3], 6)) return false;
        boolean anyZero = false;
        int[] others = {0, 1, 2, 4};
        for (int idx : others) {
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
