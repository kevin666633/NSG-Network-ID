package com.nsgmod.networkid;

import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java parser for decoded LTE/NR RRC signaling messages in NSG.
 *
 * <p>Extracts only the parameters required to produce domestic network identification
 * results (vendor, 5G features, TDD slot patterns, SSB beam count, DSS, 1024QAM, HSR).
 * Intentionally excludes ZTE/Huawei shared {@code srs-SwitchingTimeRequest} and
 * {@code uplinkTxSwitchRequest-r16} capability inquiries.
 */
public final class SignalingParser {

    private SignalingParser() {
    }

    public enum MessageKind {
        UNKNOWN,
        LTE_SIB1,
        LTE_SIB2,
        NR_SIB1,
        NR_UE_CAP_ENQUIRY,
        NR_RRC_SETUP,
        NR_RRC_RECONFIG
    }

    public enum HsrStatus {
        NONE,
        CANDIDATE,
        CONFIRMED
    }

    public static final class ParsedSignaling {
        public MessageKind kind = MessageKind.UNKNOWN;
        public boolean isTruncated;

        // Packet header metadata (NSG OTA packet headers)
        public boolean isNrPacket;
        public boolean isLtePacket;
        public Integer packetPci;
        public Integer packetFrequency;
        public String packetPlmn;
        /** Normalized cell identity (from SIB1 cellIdentity or NR Global Cell Identity). */
        public String packetCellId;
        /** Numeric ECI (28-bit) / NCI (36-bit) when parseable from SIB1 cellIdentity. */
        public Long packetCellIdNumeric;
        /** Target NR cell PCI/SSB-ARFCN from RRCReconfiguration spCellConfigCommon (HO / SCG change). */
        public Integer targetNrPci;
        public Integer targetNrArfcn;
        /** PLMNs in order of appearance in SIB1 plmn-IdentityInfoList / plmn-IdentityList (e.g. "46000"). */
        public final java.util.List<String> sib1Plmns = new java.util.ArrayList<>();

        // LTE SIB2
        public int[] lteDeltaFPucch; // length 5: Format1, Format1b, Format2, Format2a, Format2b
        public String lteVendor;
        public boolean lteMbsfnPresent;

        // NR SIB1 / spCellConfigCommon vendor & configuration clues
        public boolean isNrSib1;
        public Integer p0Nominal;
        public Integer p0NominalWithGrant;
        public Integer msg1FrequencyStart;
        public boolean hasSib1Sul;
        public boolean hasRanac;
        public boolean imsEmergencySupport;
        public boolean useFullResumeId;

        // NR UE Capability Enquiry clues (NO SRS / NO UL Tx Switch)
        public boolean isNrUeCapEnquiry;
        public final Set<Integer> requestedNrBands = new HashSet<>();
        public boolean hasMaxCarriersRequested;
        public boolean hasSulBandRequest;
        public boolean hasEricssonMfbi;
        public boolean hasNokiaBandHint;
        public boolean hasZteBandHint;
        public boolean hasOmitEnDc;
        public boolean hasRrcSegAllowed;

        // NR RRC Setup / Reconfig PUCCH clues
        public boolean isNrRrcSetup;
        public boolean isNrRrcResume;
        public boolean isNrRrcReconfig;
        public Integer[] nrPucchDeltaF; // length 5: f0..f4 (nullable elements)
        public boolean hasAnyNrPucchDeltaF;
        public boolean rrcSetupMissingPucchPowerControl;

        // NR dedicated Ericsson clues (RRCSetup / RRCResume / RRCReconfiguration, SpCell scope only)
        public final Set<Integer> pdcchDmrsScramblingIds = new HashSet<>();
        public boolean hasPuschAlpha1;
        public boolean hasPuschPartialAlpha;
        public boolean hasEricssonSr31;
        public boolean hasEricssonPucchSet0;
        public boolean hasEricssonPucchSet1;
        public boolean hasEricssonPucchSets;
        public final Set<Integer> zpCsiRsIds = new HashSet<>();
        public boolean hasEricssonZpCsiRs;
        public boolean hasEricssonBetaOffsets;
        public boolean hasEricssonSrs;
        public int ericssonMacMask;
        public boolean hasEricssonMac;
        public boolean hasCsiAperiodicNoTimeRestr;
        public boolean hasCsiNonAperiodic;
        public boolean hasEricssonAperiodicCsi;

        // Other 5G features
        public HsrStatus hsrStatus = HsrStatus.NONE;
        public boolean hsrUnrestricted;
        public String tddSlotPattern;
        public String tddSlotDetail;
        /** True when a complete servingCellConfigCommon / spCellConfigCommon omits TDD config (FDD cell). */
        public boolean explicitFdd;
        public String redCapStatus;
        public Integer ssbBeamCount;
        public boolean nrFreqShift7p5;
        public boolean nrLteCrsRateMatch;
        public boolean dl1024Qam;

        public boolean hasAnySignal() {
            return kind != MessageKind.UNKNOWN
                    || !sib1Plmns.isEmpty()
                    || packetCellId != null
                    || targetNrPci != null
                    || lteVendor != null
                    || lteMbsfnPresent
                    || isNrSib1
                    || p0Nominal != null
                    || p0NominalWithGrant != null
                    || msg1FrequencyStart != null
                    || hasSib1Sul
                    || hasRanac
                    || imsEmergencySupport
                    || useFullResumeId
                    || isNrUeCapEnquiry
                    || !requestedNrBands.isEmpty()
                    || hasMaxCarriersRequested
                    || hasOmitEnDc
                    || hasRrcSegAllowed
                    || isNrRrcSetup
                    || isNrRrcResume
                    || isNrRrcReconfig
                    || hasAnyNrPucchDeltaF
                    || rrcSetupMissingPucchPowerControl
                    || !pdcchDmrsScramblingIds.isEmpty()
                    || hasPuschAlpha1
                    || hasPuschPartialAlpha
                    || hasEricssonSr31
                    || hasEricssonPucchSet0
                    || hasEricssonPucchSet1
                    || hasEricssonPucchSets
                    || !zpCsiRsIds.isEmpty()
                    || hasEricssonZpCsiRs
                    || hasEricssonBetaOffsets
                    || hasEricssonSrs
                    || ericssonMacMask != 0
                    || hasEricssonMac
                    || hasCsiAperiodicNoTimeRestr
                    || hasCsiNonAperiodic
                    || hasEricssonAperiodicCsi
                    || hsrStatus != HsrStatus.NONE
                    || hsrUnrestricted
                    || tddSlotPattern != null
                    || explicitFdd
                    || redCapStatus != null
                    || ssbBeamCount != null
                    || nrFreqShift7p5
                    || nrLteCrsRateMatch
                    || dl1024Qam;
        }
    }

    // SUL bands per domestic table (n80, n81, n82, n83, n84, n86, n89, n95, n97, n98, n99)
    private static final Set<Integer> SUL_BANDS;

    static {
        Set<Integer> s = new HashSet<>();
        Collections.addAll(s, 80, 81, 82, 83, 84, 86, 89, 95, 97, 98, 99);
        SUL_BANDS = Collections.unmodifiableSet(s);
    }

    static final int MAC_BIT_SR_PROHIBIT_16 = 1;
    static final int MAC_BIT_RETX_BSR_1280  = 1 << 1;
    static final int MAC_BIT_PHR_PER_100    = 1 << 2;
    static final int MAC_BIT_PHR_PROH_50    = 1 << 3;
    static final int MAC_BIT_PHR_PWR_DB3    = 1 << 4;
    static final int MAC_BIT_PHR_MODE_REAL  = 1 << 5;

    static boolean isEricssonMacMask(int mask) {
        return (mask & MAC_BIT_RETX_BSR_1280) != 0 && Integer.bitCount(mask) >= 5;
    }

    static boolean isEricssonZpCsiRsSet(Set<Integer> ids) {
        if (ids == null || ids.contains(0) || !ids.contains(12) || !ids.contains(13)) return false;
        int highCount = 0;
        for (int id : ids) {
            if (id >= 16 && id <= 23) highCount++;
        }
        return highCount >= 4;
    }

    static boolean isSulBand(int band) {
        return SUL_BANDS.contains(band);
    }

    // Packet header & PLMN extraction patterns
    private static final Pattern P_PACKET_PCI  = Pattern.compile("(?im)^\\s*Physical Cell Id\\s*[:=]\\s*(\\d+)");
    private static final Pattern P_PACKET_FREQ = Pattern.compile("(?im)^\\s*Frequency\\s*[:=]\\s*(\\d+)");
    private static final Pattern P_PACKET_GCI  = Pattern.compile("(?im)^\\s*NR Global Cell Identity\\s*[:=]\\s*(0x[0-9a-f]+|\\d+)");
    private static final Pattern P_CELL_ID_IE  = Pattern.compile("(?i)\\bcellIdentity\\b\\s*(?:[:=]\\s*|\\s+)([^\r\n,}\\]]+)");
    private static final Pattern P_ASN_PHYS_CELL_ID = Pattern.compile("(?i)\\bphysCellId\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_ASN_ABS_FREQ_SSB = Pattern.compile("(?i)\\babsoluteFrequencySSB\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");

    // LTE deltaFList-PUCCH patterns (handle "deltaF0 (1)", ": deltaF-2", "= 1", etc.)
    private static final Pattern P_LTE_F1  = Pattern.compile("(?i)\\bdeltaF-PUCCH-Format1\\b\\s*(?:[:=]\\s*|\\s+)(?:deltaF\\s*)?(-?\\d+)");
    private static final Pattern P_LTE_F1B = Pattern.compile("(?i)\\bdeltaF-PUCCH-Format1b\\b\\s*(?:[:=]\\s*|\\s+)(?:deltaF\\s*)?(-?\\d+)");
    private static final Pattern P_LTE_F2  = Pattern.compile("(?i)\\bdeltaF-PUCCH-Format2\\b\\s*(?:[:=]\\s*|\\s+)(?:deltaF\\s*)?(-?\\d+)");
    private static final Pattern P_LTE_F2A = Pattern.compile("(?i)\\bdeltaF-PUCCH-Format2a\\b\\s*(?:[:=]\\s*|\\s+)(?:deltaF\\s*)?(-?\\d+)");
    private static final Pattern P_LTE_F2B = Pattern.compile("(?i)\\bdeltaF-PUCCH-Format2b\\b\\s*(?:[:=]\\s*|\\s+)(?:deltaF\\s*)?(-?\\d+)");
    private static final Pattern P_MBSFN_LIST = Pattern.compile("(?i)\\bmbsfn-SubframeConfigList\\b");
    private static final Pattern P_MBSFN_ACTIVE = Pattern.compile(
            "(?i)\\bmbsfn-SubframeConfig\\b|\\bradioframeAllocationPeriod\\b|\\bsubframeAllocation\\b|\\boneFrame\\b|\\bfourFrames\\b");

    // NR SIB1 patterns
    private static final Pattern P_P0_NOMINAL = Pattern.compile("(?i)\\bp0-nominal\\b\\s*(?:[:=]\\s*|\\s+)(-?\\d+)");
    private static final Pattern P_P0_GRANT   = Pattern.compile("(?i)\\bp0-NominalWithGrant\\b\\s*(?:[:=]\\s*|\\s+)(-?\\d+)");
    private static final Pattern P_MSG1_FREQ  = Pattern.compile("(?i)\\bmsg1-FrequencyStart\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_SIB1_SUL   = Pattern.compile("(?i)\\bsupplementaryUplink\\b(?!\\s*(?:[:=]|->)?\\s*(?:absent|null|none|release)\\b)");
    private static final Pattern P_RANAC      = Pattern.compile("(?i)\\branac\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_IMS_EMERG  = Pattern.compile("(?i)\\bims-EmergencySupport\\b\\s*(?:[:=]\\s*|\\s+)(?:true|1)\\b");
    private static final Pattern P_USE_FULL_RESUME_ID = Pattern.compile("(?i)\\buseFullResumeID\\b\\s*(?:[:=]\\s*|\\s+)(?:true|1)\\b");
    private static final Pattern P_HSR_FLAG   = Pattern.compile("(?i)\\bhighSpeedMeasFlag-r16\\b\\s*(?:[:=]\\s*|\\s+)(?:true|1)\\b");
    private static final Pattern P_RESTRICTED = Pattern.compile("(?i)\\brestrictedSetConfig\\b\\s*(?:[:=]\\s*|\\s+)(restrictedSetTypeA|restrictedSetTypeB|unrestrictedSet)\\b");
    private static final Pattern P_FREQ_7P5   = Pattern.compile("(?i)\\bfrequencyShift7p5khz\\b\\s*(?:[:=]\\s*|\\s+)(?:true|1)\\b");
    private static final Pattern P_LTE_CRS    = Pattern.compile("(?i)\\blte-CRS-ToMatchAround\\b(?!\\s*(?:[:=]|->)?\\s*(?:release|null|none|absent)\\b)");

    // RedCap patterns
    private static final Pattern P_REDCAP_COMMON = Pattern.compile("(?i)\\bredCap-ConfigCommon-r17\\b(?!\\s*(?:[:=]|->)?\\s*(?:release|null|none|absent)\\b)");
    private static final Pattern P_REDCAP_1RX    = Pattern.compile("(?i)\\bcellBarredRedCap1Rx-r17\\b\\s*(?:[:=]\\s*|\\s+)(notBarred|barred)\\b");
    private static final Pattern P_REDCAP_2RX    = Pattern.compile("(?i)\\bcellBarredRedCap2Rx-r17\\b\\s*(?:[:=]\\s*|\\s+)(notBarred|barred)\\b");
    private static final Pattern P_REDCAP_SINGLE = Pattern.compile("(?i)\\bcellBarredRedCap-r17\\b\\s*(?:[:=]\\s*|\\s+)(notBarred|barred)\\b");

    // SSB patterns
    private static final Pattern P_IN_ONE_GROUP  = Pattern.compile("(?i)\\binOneGroup\\b\\s*(?:[:=]\\s*|\\s+)([^\r\n,}\\]]+)");
    private static final Pattern P_GROUP_PRES    = Pattern.compile("(?i)\\bgroupPresence\\b\\s*(?:[:=]\\s*|\\s+)([^\r\n,}\\]]+)");
    private static final Pattern P_SHORT_BMP     = Pattern.compile("(?i)\\bshortBitmap\\b\\s*(?:[:=]\\s*|\\s+)([^\r\n,}\\]]+)");
    private static final Pattern P_MED_BMP       = Pattern.compile("(?i)\\bmediumBitmap\\b\\s*(?:[:=]\\s*|\\s+)([^\r\n,}\\]]+)");
    private static final Pattern P_LONG_BMP      = Pattern.compile("(?i)\\blongBitmap\\b\\s*(?:[:=]\\s*|\\s+)([^\r\n,}\\]]+)");

    // TDD pattern fields
    private static final Pattern P_TDD_SCS       = Pattern.compile("(?i)\\breferenceSubcarrierSpacing\\b\\s*(?:[:=]\\s*|\\s+)(kHz\\d+)\\b");
    private static final Pattern P_TDD_PERIOD    = Pattern.compile("(?i)\\bdl-UL-TransmissionPeriodicity(?:-v1530)?\\b\\s*(?:[:=]\\s*|\\s+)(ms\\d+(?:p\\d+)?)\\b");
    private static final Pattern P_TDD_DL_SLOTS  = Pattern.compile("(?i)\\bnrofDownlinkSlots\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_TDD_DL_SYM    = Pattern.compile("(?i)\\bnrofDownlinkSymbols\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_TDD_UL_SLOTS  = Pattern.compile("(?i)\\bnrofUplinkSlots\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_TDD_UL_SYM    = Pattern.compile("(?i)\\bnrofUplinkSymbols\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");

    // UE Capability Enquiry patterns (strictly excluding srs-SwitchingTimeRequest and uplinkTxSwitchRequest-r16)
    private static final Pattern P_BAND_NR       = Pattern.compile("(?i)\\bbandNR(?:-r\\d+)?\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_MAX_CARRIERS  = Pattern.compile("(?i)\\bmaxCarriersRequested(?:DL|UL)\\b");
    private static final Pattern P_OMIT_ENDC     = Pattern.compile("(?i)\\bomitEN-DC\\b\\s*(?:[:=]\\s*|\\s+)(?:true|1)\\b");
    private static final Pattern P_RRC_SEG       = Pattern.compile("(?i)\\brrc-SegAllowed-r16\\b(?!\\s*(?:[:=]|->)?\\s*(?:false|0|absent|null|none)\\b)");

    // NR RRC Setup patterns
    private static final Pattern P_NR_DELTAF     = Pattern.compile("(?i)\\bdeltaF-PUCCH-f([0-4])\\b\\s*(?:[:=]\\s*|\\s+)(-?\\d+)");

    // NR RRC Reconfiguration 1024QAM
    private static final Pattern P_MCS_1024      = Pattern.compile("(?i)\\bmcs-Table(?:-r17)?\\b\\s*(?:[:=]\\s*|\\s+)qam1024\\b");

    // NR dedicated Ericsson RRC patterns (SpCell scope)
    private static final Pattern P_PDCCH_SCRAMBLING   = Pattern.compile("(?i)\\bpdcch-DMRS-ScramblingID\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_ALPHA_VAL          = Pattern.compile("(?i)\\balpha\\b\\s*(?:[:=]\\s*|\\s+)(alpha(?:0[4-9]|0|1))\\b");
    private static final Pattern P_SR_RESOURCE_31     = Pattern.compile("(?i)\\bresource\\b\\s*(?:[:=]\\s*|\\s+)31\\b");
    private static final Pattern P_PUCCH_SET_ID       = Pattern.compile("(?i)\\bpucch-ResourceSetId\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_INT_TOKEN          = Pattern.compile("\\b(\\d+)\\b");
    private static final Pattern P_ZP_CSI_RS_ID       = Pattern.compile("(?i)\\bzp-CSI-RS-ResourceId\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_BETA_ACK1          = Pattern.compile("(?i)\\bbetaOffsetACK-Index1\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_BETA_ACK2          = Pattern.compile("(?i)\\bbetaOffsetACK-Index2\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_BETA_ACK3          = Pattern.compile("(?i)\\bbetaOffsetACK-Index3\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_BETA_CSI1          = Pattern.compile("(?i)\\bbetaOffsetCSI-Part1-Index1\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_BETA_CSI2          = Pattern.compile("(?i)\\bbetaOffsetCSI-Part2-Index1\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_SRS_COMB2          = Pattern.compile("(?i)\\btransmissionComb\\b[\\s\\S]{0,80}?\\bn2\\b");
    private static final Pattern P_SRS_START4         = Pattern.compile("(?i)\\bstartPosition\\b\\s*(?:[:=]\\s*|\\s+)4\\b");
    private static final Pattern P_SRS_SEQ0           = Pattern.compile("(?i)\\bsequenceId\\b\\s*(?:[:=]\\s*|\\s+)0\\b");
    private static final Pattern P_SRS_RES_ID         = Pattern.compile("(?i)\\bsrs-ResourceId\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_MAC_SR_PROHIBIT_16 = Pattern.compile("(?i)\\bsr-ProhibitTimer\\b\\s*(?:[:=]\\s*|\\s+)ms16\\b");
    private static final Pattern P_MAC_RETX_BSR_1280  = Pattern.compile("(?i)\\bretxBSR-Timer\\b\\s*(?:[:=]\\s*|\\s+)sf1280\\b");
    private static final Pattern P_MAC_PHR_PER_100    = Pattern.compile("(?i)\\bphr-PeriodicTimer\\b\\s*(?:[:=]\\s*|\\s+)sf100\\b");
    private static final Pattern P_MAC_PHR_PROH_50    = Pattern.compile("(?i)\\bphr-ProhibitTimer\\b\\s*(?:[:=]\\s*|\\s+)sf50\\b");
    private static final Pattern P_MAC_PHR_PWR_DB3    = Pattern.compile("(?i)\\bphr-Tx-PowerFactorChange\\b\\s*(?:[:=]\\s*|\\s+)dB3\\b");
    private static final Pattern P_MAC_PHR_MODE_REAL  = Pattern.compile("(?i)\\bphr-ModeOtherCG\\b\\s*(?:[:=]\\s*|\\s+)real\\b");
    private static final Pattern P_CSI_APERIODIC      = Pattern.compile("(?i)\\baperiodic\\b");
    private static final Pattern P_CSI_NON_APERIODIC  = Pattern.compile("(?i)\\b(?:periodic|semiPersistentOnPUCCH|semiPersistentOnPUSCH)\\b");
    private static final Pattern P_CSI_TIME_RESTR_OFF = Pattern.compile("(?i)\\btimeRestrictionForChannelMeasurements\\b\\s*(?:[:=]\\s*|\\s+)notConfigured\\b");

    // Bitstring helpers
    private static final Pattern P_BIN_PREFIX    = Pattern.compile("(?i)(?:0b|'([01\\s]+)'b|([01]{4,64})|([01]{4}(?:\\s+[01]{4})+))");
    private static final Pattern P_BIN_DIGITS    = Pattern.compile("([01][01\\s]{3,})");
    private static final Pattern P_HEX_PREFIX    = Pattern.compile("(?i)(?:0x|'([0-9a-f\\s]+)'h)\\s*([0-9a-f\\s]*)");
    private static final Pattern P_HEX_BARE      = Pattern.compile("(?i)\\b([0-9a-f]{1,16})\\b");

    public static ParsedSignaling parse(String title, String body) {
        ParsedSignaling out = new ParsedSignaling();
        if (body == null || body.isEmpty()) {
            return out;
        }

        String safeTitle = title == null ? "" : title;

        out.packetPci = extractInt(P_PACKET_PCI, body);
        out.packetFrequency = extractInt(P_PACKET_FREQ, body);
        out.packetPlmn = extractPacketPlmn(body);

        boolean hasLteDeltaF = body.contains("deltaFList-PUCCH") || body.contains("deltaF-PUCCH-Format1");
        boolean hasLteMbsfn = P_MBSFN_LIST.matcher(body).find();
        boolean isRrcReconfigEnvelope = isRrcReconfigEnvelope(safeTitle, body);
        boolean isLteSib1 = !isRrcReconfigEnvelope && isLteSib1Message(safeTitle, body);
        boolean isNrSib1 = !isRrcReconfigEnvelope && !isLteSib1 && isNrSib1Message(safeTitle, body);
        boolean isUeCap = isUeCapabilityEnquiry(safeTitle, body);
        boolean isNrRrcSetup = isNrRrcSetupMessage(safeTitle, body);
        boolean isNrRrcResume = isNrRrcResumeMessage(safeTitle, body);
        boolean isNrReconfig = isNrRrcReconfigMessage(safeTitle, body, isRrcReconfigEnvelope, isNrSib1);

        if (isTruncatedBody(body)) {
            out.isTruncated = true;
            String lowerTitle = safeTitle.toLowerCase(Locale.ROOT);
            out.isNrPacket = body.contains("NR5G")
                    || isNrSib1 || isUeCap || isNrRrcSetup || isNrRrcResume || isNrReconfig
                    || lowerTitle.contains("nr5g")
                    || lowerTitle.contains("nr-rrc")
                    || lowerTitle.contains("nr rrc");
            out.isLtePacket = body.contains("LTE RRC")
                    || body.contains("LTE-RRC")
                    || body.contains("LTE_")
                    || body.contains("rrcConnectionSetup")
                    || body.contains("rrcConnectionReconfiguration")
                    || body.contains("RRCConnectionReconfiguration")
                    || isLteSib1
                    || hasLteDeltaF
                    || lowerTitle.contains("lte");
            return out;
        }

        if (isLteSib1) {
            out.kind = MessageKind.LTE_SIB1;
            out.sib1Plmns.addAll(extractSib1Plmns(body));
            extractSib1CellId(body, out);
        }

        if (hasLteDeltaF || (hasLteMbsfn && !isNrSib1)) {
            if (out.kind == MessageKind.UNKNOWN) out.kind = MessageKind.LTE_SIB2;
            parseLteSib2(body, out);
        }

        if (isNrSib1) {
            if (out.kind == MessageKind.UNKNOWN) out.kind = MessageKind.NR_SIB1;
            if (!isNrRrcSetup && !isNrRrcResume && !isUeCap) {
                out.isNrSib1 = true;
            }
            out.sib1Plmns.addAll(extractSib1Plmns(body));
            extractSib1CellId(body, out);
            parseNrSib1(body, out);
        }

        if (isUeCap) {
            if (out.kind == MessageKind.UNKNOWN) out.kind = MessageKind.NR_UE_CAP_ENQUIRY;
            out.isNrUeCapEnquiry = true;
            parseNrUeCapEnquiry(body, out);
        }

        if (isNrRrcSetup) {
            if (out.kind == MessageKind.UNKNOWN) out.kind = MessageKind.NR_RRC_SETUP;
            out.isNrRrcSetup = true;
            parseNrRrcSetup(body, out, true);
        } else if (isNrRrcResume) {
            if (out.kind == MessageKind.UNKNOWN) out.kind = MessageKind.NR_RRC_SETUP;
            out.isNrRrcResume = true;
            parseNrRrcSetup(body, out, false);
        }

        if (isNrReconfig) {
            if (out.kind == MessageKind.UNKNOWN) out.kind = MessageKind.NR_RRC_RECONFIG;
            out.isNrRrcReconfig = true;
            parseNrRrcReconfig(body, out);
        }

        out.isNrPacket = body.contains("NR5G")
                || isNrSib1 || isUeCap || isNrRrcSetup || isNrRrcResume || isNrReconfig;
        out.isLtePacket = body.contains("LTE RRC")
                || body.contains("LTE-RRC")
                || body.contains("LTE_")
                || body.contains("rrcConnectionSetup")
                || body.contains("rrcConnectionReconfiguration")
                || body.contains("RRCConnectionReconfiguration")
                || isLteSib1
                || out.kind == MessageKind.LTE_SIB2;

        if ((out.packetPlmn == null || out.packetPlmn.isEmpty()) && !out.sib1Plmns.isEmpty()) {
            out.packetPlmn = out.sib1Plmns.get(0);
        }

        return out;
    }

    private static boolean isRrcReconfigEnvelope(String title, String body) {
        String lowerTitle = title.toLowerCase(Locale.ROOT);
        return body.contains("rrcReconfiguration")
                || body.contains("RRCReconfiguration")
                || body.contains("rrcConnectionReconfiguration")
                || body.contains("RRCConnectionReconfiguration")
                || body.contains("mobilityFromNRCommand")
                || body.contains("mobilityFromEUTRACommand")
                || lowerTitle.contains("rrcreconfiguration")
                || lowerTitle.contains("rrcconnectionreconfiguration")
                || lowerTitle.contains("mobilityfrom");
    }

    private static boolean isLteSib1Message(String title, String body) {
        if (body.contains("NR5G")
                || body.contains("servingCellConfigCommon")
                || body.contains("plmn-IdentityInfoList")
                || body.contains("tdd-UL-DL-ConfigurationCommon")) {
            return false;
        }
        String lowerTitle = title.toLowerCase(Locale.ROOT);
        boolean saysSib1 = body.contains("systemInformationBlockType1")
                || lowerTitle.contains("sib1")
                || lowerTitle.contains("system information block type 1");
        if (!saysSib1) return false;
        return body.contains("cellAccessRelatedInfo") || body.contains("plmn-IdentityList");
    }

    private static boolean isNrSib1Message(String title, String body) {
        if (body.contains("tdd-UL-DL-ConfigurationCommon")
                || body.contains("ssb-PositionsInBurst")
                || body.contains("p0-NominalWithGrant")
                || body.contains("p0-nominal")
                || body.contains("msg1-FrequencyStart")
                || body.contains("redCap-ConfigCommon-r17")
                || body.contains("cellBarredRedCap")
                || body.contains("highSpeedMeasFlag-r16")
                || body.contains("frequencyShift7p5khz")
                || body.contains("nrofDownlinkSlots")
                || body.contains("plmn-IdentityInfoList")
                || body.contains("useFullResumeID")
                || (body.contains("NR5G") && body.contains("systemInformationBlockType1"))) {
            return true;
        }
        String lowerTitle = title.toLowerCase(Locale.ROOT);
        boolean titleSaysSib1 = lowerTitle.contains("sib1") || body.contains("SIB1") || body.contains("sib1");
        if (!titleSaysSib1) return false;
        boolean lteOnlyMarker = body.contains("systemInformationBlockType1")
                && !body.contains("servingCellConfigCommon");
        return !lteOnlyMarker && (body.contains("servingCellConfigCommon")
                || body.contains("ranac")
                || body.contains("supplementaryUplink")
                || body.contains("ims-EmergencySupport")
                || body.contains("useFullResumeID")
                || body.contains("restrictedSetConfig")
                || body.contains("lte-CRS-ToMatchAround"));
    }

    private static boolean isUeCapabilityEnquiry(String title, String body) {
        String lowerTitle = title.toLowerCase(Locale.ROOT);
        return body.contains("ueCapabilityEnquiry")
                || body.contains("UECapabilityEnquiry")
                || body.contains("UE-CapabilityRequestFilterNR")
                || body.contains("frequencyBandListFilter")
                || (lowerTitle.contains("uecapabilityenquiry") && body.contains("bandNR"));
    }

    private static boolean isNrRrcSetupMessage(String title, String body) {
        if (body.contains("rrcConnectionSetup") && !body.contains("masterCellGroup")) {
            return false;
        }
        String lowerTitle = title.toLowerCase(Locale.ROOT);
        if (body.contains("rrcSetupComplete") || body.contains("rrcSetupRequest")
                || lowerTitle.contains("rrcsetupcomplete") || lowerTitle.contains("rrcsetuprequest")) {
            return false;
        }
        return body.contains("rrcSetup")
                || body.contains("RRCSetup")
                || lowerTitle.contains("rrcsetup");
    }

    private static boolean isNrRrcResumeMessage(String title, String body) {
        if (body.contains("rrcConnectionResume") && !body.contains("masterCellGroup")) {
            return false;
        }
        return body.contains("rrcResume")
                || body.contains("RRCResume")
                || title.toLowerCase(Locale.ROOT).contains("rrcresume");
    }

    private static boolean isNrRrcReconfigMessage(String title, String body,
                                                  boolean isEnvelope, boolean isNrSib1) {
        if (body.contains("rrcReconfiguration")
                || body.contains("RRCReconfiguration")
                || title.toLowerCase(Locale.ROOT).contains("rrcreconfiguration")) {
            return true;
        }
        if (isEnvelope) {
            // LTE RRCConnectionReconfiguration or MobilityFrom* — only treat as NR reconfig
            // if it actually carries embedded NR config (e.g. EN-DC SCG / handover to NR).
            return body.contains("spCellConfigCommon")
                    || body.contains("spCellConfigDedicated")
                    || body.contains("secondaryCellGroup")
                    || body.contains("masterCellGroup")
                    || body.contains("dedicatedSIB1-Delivery")
                    || P_PDSCH_CFG.matcher(body).find()
                    || body.contains("lte-CRS-ToMatchAround");
        }
        return P_PDSCH_CFG.matcher(body).find()
                || (!isNrSib1 && body.contains("lte-CRS-ToMatchAround"));
    }

    // -----------------------------------------------------------------------
    // 1. LTE SIB2
    // -----------------------------------------------------------------------

    private static void parseLteSib2(String body, ParsedSignaling out) {
        String scope = body;
        int idx = body.indexOf("deltaFList-PUCCH");
        if (idx >= 0) {
            scope = body.substring(idx, Math.min(body.length(), idx + 1024));
        }

        Integer f1  = extractInt(P_LTE_F1, scope);
        Integer f1b = extractInt(P_LTE_F1B, scope);
        Integer f2  = extractInt(P_LTE_F2, scope);
        Integer f2a = extractInt(P_LTE_F2A, scope);
        Integer f2b = extractInt(P_LTE_F2B, scope);

        if (f1 != null && f1b != null && f2 != null && f2a != null && f2b != null) {
            out.lteDeltaFPucch = new int[]{f1, f1b, f2, f2a, f2b};
            out.lteVendor = matchLteVendor(f1, f1b, f2, f2a, f2b);
        }

        Matcher m = P_MBSFN_LIST.matcher(body);
        if (m.find()) {
            int start = m.start();
            String sub = body.substring(start, Math.min(body.length(), start + 600));
            String lower = sub.toLowerCase(Locale.ROOT);
            boolean explicitlyEmpty = lower.contains("0 items")
                    || lower.contains("empty")
                    || lower.matches("(?s)^mbsfn-subframeconfiglist\\s*[:=]?\\s*(?:\\{\\s*\\}|\\[\\s*\\]|null|absent).*");
            if (!explicitlyEmpty && P_MBSFN_ACTIVE.matcher(sub).find()) {
                out.lteMbsfnPresent = true;
            }
        }
    }

    static String matchLteVendor(int f1, int f1b, int f2, int f2a, int f2b) {
        if (f1 == 0 && f1b == 3 && f2 == 0 && f2a == 0 && f2b == 0) return "爱立信";
        if (f1 == 0 && f1b == 3 && f2 == 1 && f2a == 2 && f2b == 2) return "华为";
        if (f1 == 0 && f1b == 1 && f2 == 0 && f2a == 0 && f2b == 0) return "诺基亚/鼎桥";
        if (f1 == 2 && f1b == 3 && f2 == 1 && f2a == 2 && f2b == 2) return "中兴";
        if (f1 == 2 && f1b == 3 && f2 == -2 && f2a == 0 && f2b == 0) return "诺基亚";
        if (f1 == 0 && f1b == 1 && f2 == 2 && f2a == 2 && f2b == 2) return "三星";
        return null;
    }

    // -----------------------------------------------------------------------
    // 2. NR SIB1 & ServingCellConfigCommon (shared by SIB1 and HO RRCReconfig)
    // -----------------------------------------------------------------------

    private static void parseNrSib1(String body, ParsedSignaling out) {
        out.hasRanac = P_RANAC.matcher(body).find();
        out.imsEmergencySupport = P_IMS_EMERG.matcher(body).find();
        if (P_USE_FULL_RESUME_ID.matcher(body).find()) {
            out.useFullResumeId = true;
        }
        out.redCapStatus = parseRedCap(body);

        String commonScope = extractNamedBlock(body, "servingCellConfigCommon");
        if (commonScope == null) {
            commonScope = body;
        }
        parseNrCommonCellConfig(commonScope, out);

        // Also check top-level SIB1 body for HSR / DSS / RedCap / SUL if outside servingCellConfigCommon block
        if (out.hsrStatus != HsrStatus.CONFIRMED && P_HSR_FLAG.matcher(body).find()) {
            out.hsrStatus = HsrStatus.CONFIRMED;
        }
        if (!out.hasSib1Sul && P_SIB1_SUL.matcher(body).find()) {
            out.hasSib1Sul = true;
        }
        if (!out.nrLteCrsRateMatch && P_LTE_CRS.matcher(body).find()) {
            out.nrLteCrsRateMatch = true;
        }
    }

    private static void parseNrCommonCellConfig(String scope, ParsedSignaling out) {
        if (scope == null || scope.isEmpty()) return;

        Integer p0 = extractInt(P_P0_NOMINAL, scope);
        if (p0 != null) out.p0Nominal = p0;
        Integer p0g = extractInt(P_P0_GRANT, scope);
        if (p0g != null) out.p0NominalWithGrant = p0g;
        Integer msg1 = extractInt(P_MSG1_FREQ, scope);
        if (msg1 != null) out.msg1FrequencyStart = msg1;
        if (P_SIB1_SUL.matcher(scope).find()) out.hasSib1Sul = true;

        // High-Speed Rail
        if (P_HSR_FLAG.matcher(scope).find()) {
            out.hsrStatus = HsrStatus.CONFIRMED;
        } else {
            Matcher rm = P_RESTRICTED.matcher(scope);
            while (rm.find()) {
                String val = rm.group(1);
                if (val != null) {
                    if ("unrestrictedSet".equalsIgnoreCase(val)) {
                        out.hsrUnrestricted = true;
                    } else if (out.hsrStatus == HsrStatus.NONE) {
                        out.hsrStatus = HsrStatus.CANDIDATE;
                    }
                }
            }
        }

        // TDD UL/DL Configuration (or explicit FDD when complete ServingCellConfigCommon omits TDD)
        parseTddConfiguration(scope, out);
        if (out.tddSlotPattern == null) {
            boolean hasDlConfig = scope.contains("downlinkConfigCommon") || scope.contains("frequencyInfoDL");
            boolean hasUlConfig = scope.contains("uplinkConfigCommon") || scope.contains("initialUplinkBWP");
            if (hasDlConfig && hasUlConfig && !scope.contains("tdd-UL-DL-ConfigurationCommon")) {
                out.explicitFdd = true;
            }
        }

        // SSB Beams
        Integer beams = parseSsbBeamCount(scope);
        if (beams != null) out.ssbBeamCount = beams;

        // DSS
        if (P_FREQ_7P5.matcher(scope).find()) {
            out.nrFreqShift7p5 = true;
        }
        if (P_LTE_CRS.matcher(scope).find()) {
            out.nrLteCrsRateMatch = true;
        }
    }

    private static String parseRedCap(String body) {
        String r1 = extractGroup(P_REDCAP_1RX, body);
        String r2 = extractGroup(P_REDCAP_2RX, body);
        String single = extractGroup(P_REDCAP_SINGLE, body);
        boolean hasConfig = P_REDCAP_COMMON.matcher(body).find();

        if (r1 == null && r2 == null && single == null) {
            return hasConfig ? "支持" : null;
        }

        boolean r1Barred = "barred".equalsIgnoreCase(r1);
        boolean r2Barred = "barred".equalsIgnoreCase(r2);
        boolean r1NotBarred = "notBarred".equalsIgnoreCase(r1);
        boolean r2NotBarred = "notBarred".equalsIgnoreCase(r2);

        if (r1 != null && r2 != null) {
            if (r1NotBarred && r2NotBarred) return "支持";
            if (r1Barred && r2NotBarred) return "仅2Rx";
            if (r1NotBarred && r2Barred) return "仅1Rx";
            if (r1Barred && r2Barred) return "禁止";
        }

        if (single != null) {
            if ("barred".equalsIgnoreCase(single)) {
                return "禁止";
            }
            if (r1 == null && r2 == null) {
                return "支持";
            }
        }

        if (r1Barred || r2Barred) {
            if (r1NotBarred) return "仅1Rx";
            if (r2NotBarred) return "仅2Rx";
            return "禁止";
        }
        return "支持";
    }

    private static Integer parseSsbBeamCount(String body) {
        String searchRegion = body;
        int idx = body.indexOf("ssb-PositionsInBurst");
        if (idx >= 0) {
            searchRegion = body.substring(idx, Math.min(body.length(), idx + 800));
        }

        String inOneGroup = extractGroup(P_IN_ONE_GROUP, searchRegion);
        if (inOneGroup != null) {
            int inGroupOnes = countBitStringOnes(inOneGroup);
            if (inGroupOnes > 0) {
                String groupPres = extractGroup(P_GROUP_PRES, searchRegion);
                int groupMult = 1;
                if (groupPres != null) {
                    int gpOnes = countBitStringOnes(groupPres);
                    if (gpOnes > 0) groupMult = gpOnes;
                }
                return inGroupOnes * groupMult;
            }
        }

        for (Pattern p : new Pattern[]{P_SHORT_BMP, P_MED_BMP, P_LONG_BMP}) {
            String val = extractGroup(p, searchRegion);
            if (val != null) {
                int ones = countBitStringOnes(val);
                if (ones > 0) return ones;
            }
        }
        return null;
    }

    static int countBitStringOnes(String raw) {
        if (raw == null) return 0;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return 0;

        // 1. Explicit binary: '11110000'B or 0b11110000
        String lower = trimmed.toLowerCase(Locale.ROOT);
        int quoteB = lower.indexOf("'b");
        if (quoteB > 0) {
            int firstQuote = trimmed.indexOf('\'');
            if (firstQuote >= 0 && firstQuote < quoteB) {
                return countOnesInBinaryDigits(trimmed.substring(firstQuote + 1, quoteB));
            }
        }
        if (lower.startsWith("0b")) {
            int end = 2;
            while (end < lower.length()) {
                char c = lower.charAt(end);
                if (c == '0' || c == '1' || c == ' ') end++;
                else break;
            }
            return countOnesInBinaryDigits(lower.substring(2, end));
        }

        // 2. Explicit hex: 'F0'H or 0xF0
        int quoteH = lower.indexOf("'h");
        if (quoteH > 0) {
            int firstQuote = trimmed.indexOf('\'');
            if (firstQuote >= 0 && firstQuote < quoteH) {
                return countOnesInHexDigits(trimmed.substring(firstQuote + 1, quoteH));
            }
        }
        if (lower.startsWith("0x")) {
            return countOnesInHexDigits(lower.substring(2));
        }

        // 3. Unquoted binary string (>= 4 binary digits, e.g. "11110000", "1111 0000", "11110000 (0xf0)")
        String beforeParen = trimmed;
        int parenIdx = trimmed.indexOf('(');
        if (parenIdx > 0) {
            beforeParen = trimmed.substring(0, parenIdx).trim();
        }
        Matcher binMatcher = P_BIN_DIGITS.matcher(beforeParen);
        if (binMatcher.find()) {
            String candidate = binMatcher.group(1).replaceAll("\\s+", "");
            if (candidate.length() >= 4 && candidate.equals(beforeParen.replaceAll("\\s+", ""))) {
                return countOnesInBinaryDigits(candidate);
            }
        }

        // 4. Fallback bare hex (e.g., "F0", "80")
        Matcher hexMatcher = P_HEX_BARE.matcher(beforeParen);
        if (hexMatcher.find()) {
            return countOnesInHexDigits(hexMatcher.group(1));
        }
        return 0;
    }

    private static int countOnesInBinaryDigits(String s) {
        int count = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '1') count++;
        }
        return count;
    }

    private static int countOnesInHexDigits(String s) {
        int count = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int v = Character.digit(c, 16);
            if (v >= 0) {
                count += Integer.bitCount(v);
            } else if (!Character.isWhitespace(c)) {
                break;
            }
        }
        return count;
    }

    // -----------------------------------------------------------------------
    // TDD UL/DL Configuration Parser
    // -----------------------------------------------------------------------

    private static final class TddPattern {
        String periodicityToken;
        double periodicityMs = -1;
        int dlSlots = -1;
        int dlSymbols = 0;
        int ulSlots = -1;
        int ulSymbols = 0;

        boolean isValid() {
            return periodicityToken != null && dlSlots >= 0 && ulSlots >= 0;
        }
    }

    private static void parseTddConfiguration(String body, ParsedSignaling out) {
        String block = extractNamedBlock(body, "tdd-UL-DL-ConfigurationCommon");
        if (block == null) return;

        int scsKhz = -1;
        Matcher scsM = P_TDD_SCS.matcher(block);
        if (scsM.find()) {
            scsKhz = parseScsKhz(scsM.group(1));
        }

        String p1Block = extractNamedBlock(block, "pattern1");
        String p2Block = extractNamedBlock(block, "pattern2");
        TddPattern p1 = parseSingleTddPattern(p1Block != null ? p1Block : block);
        TddPattern p2 = p2Block != null ? parseSingleTddPattern(p2Block) : null;

        if (p1 == null || !p1.isValid()) return;

        int total = 0;
        int dl = 0;
        boolean hasP2 = (p2 != null && p2.isValid());
        TddPattern[] ps = hasP2 ? new TddPattern[]{p1, p2} : new TddPattern[]{p1};
        for (TddPattern p : ps) {
            int slots = p.dlSlots + p.ulSlots;
            int special = 0;
            if (scsKhz > 0 && p.periodicityMs > 0) {
                int t = (int) Math.round(p.periodicityMs * (scsKhz / 15.0));
                if (t > slots) special = t - slots;
            } else if (p.dlSymbols > 0 || p.ulSymbols > 0) {
                special = 1;
            }
            slots += special;
            total += slots;
            dl += p.dlSlots;
            if (special > 0 && p.dlSymbols >= p.ulSymbols && (p.dlSymbols > 0 || p.ulSymbols > 0)) {
                dl += special;
            }
        }
        if (total <= 0) return;
        int d = (int) Math.round(dl * 10.0 / total);
        d = Math.max(0, Math.min(10, d));
        out.tddSlotPattern = d + ":" + (10 - d);
        out.tddSlotDetail = formatTddDetail(p1, hasP2 ? p2 : null, scsKhz);
    }

    private static TddPattern parseSingleTddPattern(String block) {
        if (block == null || block.isEmpty()) return null;
        TddPattern target = new TddPattern();
        Matcher perM = P_TDD_PERIOD.matcher(block);
        while (perM.find()) {
            target.periodicityToken = perM.group(1);
            target.periodicityMs = parsePeriodMs(target.periodicityToken);
        }
        Integer dSlots = extractInt(P_TDD_DL_SLOTS, block);
        if (dSlots != null) target.dlSlots = dSlots;
        Integer dSym = extractInt(P_TDD_DL_SYM, block);
        if (dSym != null) target.dlSymbols = dSym;
        Integer uSlots = extractInt(P_TDD_UL_SLOTS, block);
        if (uSlots != null) target.ulSlots = uSlots;
        Integer uSym = extractInt(P_TDD_UL_SYM, block);
        if (uSym != null) target.ulSymbols = uSym;
        return target;
    }

    private static String formatTddDetail(TddPattern p1, TddPattern p2, int scsKhz) {
        StringBuilder sb = new StringBuilder();
        sb.append(formatPeriodMs(p1.periodicityMs, p1.periodicityToken)).append("ms");
        if (p2 != null) {
            sb.append('+').append(formatPeriodMs(p2.periodicityMs, p2.periodicityToken)).append("ms");
        }
        sb.append(' ').append(formatSlotsOnly(p1, scsKhz));
        if (p2 != null) {
            sb.append('+').append(formatSlotsOnly(p2, scsKhz));
        }
        String s1 = formatSpecialSymbols(p1);
        String s2 = p2 != null ? formatSpecialSymbols(p2) : null;
        if (s1 != null && s2 != null) {
            if (s1.equals(s2)) {
                sb.append(" (").append(s1).append(')');
            } else {
                sb.append(" (").append(s1).append('/').append(s2).append(')');
            }
        } else if (s1 != null) {
            sb.append(" (").append(s1).append(')');
        } else if (s2 != null) {
            sb.append(" (").append(s2).append(')');
        }
        return sb.toString();
    }

    private static int parseScsKhz(String s) {
        if (s == null) return -1;
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.equals("khz15")) return 15;
        if (lower.equals("khz30")) return 30;
        if (lower.equals("khz60")) return 60;
        if (lower.equals("khz120")) return 120;
        return -1;
    }

    private static double parsePeriodMs(String token) {
        if (token == null) return -1;
        String lower = token.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("ms")) return -1;
        String num = lower.substring(2).replace('p', '.');
        try {
            return Double.parseDouble(num);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String formatPeriodMs(double ms, String rawToken) {
        if (ms <= 0) return rawToken != null ? rawToken : "?";
        if (Math.abs(ms - Math.rint(ms)) < 1e-6) {
            return String.valueOf((int) Math.rint(ms));
        }
        return String.valueOf(ms);
    }

    private static String formatSlotsOnly(TddPattern p, int scsKhz) {
        int flexOrSpecial = 0;
        if (scsKhz > 0 && p.periodicityMs > 0) {
            int totalSlots = (int) Math.round(p.periodicityMs * (scsKhz / 15.0));
            int rem = totalSlots - p.dlSlots - p.ulSlots;
            if (rem > 0) flexOrSpecial = rem;
        } else if (p.dlSymbols > 0 || p.ulSymbols > 0) {
            flexOrSpecial = 1;
        }

        StringBuilder sb = new StringBuilder();
        sb.append(p.dlSlots).append('D');
        if (p.dlSymbols > 0 || p.ulSymbols > 0) {
            sb.append(Math.max(1, flexOrSpecial)).append('S');
        } else if (flexOrSpecial > 0) {
            sb.append(flexOrSpecial).append('F');
        }
        sb.append(p.ulSlots).append('U');
        return sb.toString();
    }

    private static String formatSpecialSymbols(TddPattern p) {
        if (p.dlSymbols == 0 && p.ulSymbols == 0) return null;
        int flex = Math.max(0, 14 - p.dlSymbols - p.ulSymbols);
        return p.dlSymbols + ":" + flex + ":" + p.ulSymbols;
    }

    // -----------------------------------------------------------------------
    // 3. NR UE Capability Enquiry (NO SRS / NO UL Tx Switch)
    // -----------------------------------------------------------------------

    private static void parseNrUeCapEnquiry(String body, ParsedSignaling out) {
        Matcher bandM = P_BAND_NR.matcher(body);
        while (bandM.find()) {
            try {
                int band = Integer.parseInt(bandM.group(1));
                out.requestedNrBands.add(band);
                if (SUL_BANDS.contains(band)) {
                    out.hasSulBandRequest = true;
                }
                if (band >= 257) {
                    out.hasZteBandHint = true;
                }
            } catch (NumberFormatException ignored) {
            }
        }

        if ((out.requestedNrBands.contains(14) && out.requestedNrBands.contains(28))
                || (out.requestedNrBands.contains(41) && out.requestedNrBands.contains(90))) {
            out.hasEricssonMfbi = true;
        }
        if (out.requestedNrBands.contains(26) || out.requestedNrBands.contains(65)) {
            out.hasNokiaBandHint = true;
        }
        boolean hasCmccZteBands = out.requestedNrBands.contains(28)
                && out.requestedNrBands.contains(41)
                && out.requestedNrBands.contains(79);
        boolean hasCtCuZteBands = out.requestedNrBands.contains(1)
                && out.requestedNrBands.contains(78)
                && (out.requestedNrBands.contains(5) || out.requestedNrBands.contains(8));
        if (hasCmccZteBands || hasCtCuZteBands) {
            out.hasZteBandHint = true;
        }

        out.hasMaxCarriersRequested = P_MAX_CARRIERS.matcher(body).find();
        out.hasOmitEnDc = P_OMIT_ENDC.matcher(body).find();
        out.hasRrcSegAllowed = P_RRC_SEG.matcher(body).find();
    }

    // -----------------------------------------------------------------------
    // 4. NR RRC Setup / Resume
    // -----------------------------------------------------------------------

    private static void parseNrRrcSetup(String body, ParsedSignaling out, boolean allowMissingPucchHint) {
        String scope = stripNamedBlocks(body, "sCellToAddModList", "sCellToReleaseList");
        boolean any = extractNrPucchDeltaF(scope, out);
        parseNrDedicatedEricssonClues(scope, out);

        if (!any && allowMissingPucchHint) {
            boolean hasCompleteNrSetupStructure = (scope.contains("spCellConfigDedicated")
                    || scope.contains("masterCellGroup"))
                    && (scope.contains("uplinkConfig")
                    || scope.contains("initialUplinkBWP")
                    || scope.contains("pucch-Config"));
            if (hasCompleteNrSetupStructure && !scope.contains("pucch-PowerControl")) {
                out.rrcSetupMissingPucchPowerControl = true;
            }
        }
    }

    private static boolean extractNrPucchDeltaF(String scope, ParsedSignaling out) {
        Integer[] vals = out.nrPucchDeltaF != null ? out.nrPucchDeltaF : new Integer[5];
        boolean any = false;
        Matcher m = P_NR_DELTAF.matcher(scope);
        while (m.find()) {
            try {
                int idx = Integer.parseInt(m.group(1));
                int val = Integer.parseInt(m.group(2));
                if (idx >= 0 && idx < 5) {
                    vals[idx] = val;
                    any = true;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        if (any) {
            out.nrPucchDeltaF = vals;
            out.hasAnyNrPucchDeltaF = true;
        }
        return any;
    }

    // -----------------------------------------------------------------------
    // 5. NR RRC Reconfiguration (including Handover & EN-DC SCG Addition/Change)
    // -----------------------------------------------------------------------

    private static final Pattern P_PDSCH_CFG     = Pattern.compile("(?i)\\bpdsch-Config\\b");

    private static void parseNrRrcReconfig(String body, ParsedSignaling out) {
        // Strip SCell lists so SCell TDD/power/MCS configs never pollute the serving PCell/PSCell
        String spCellScope = stripNamedBlocks(body, "sCellToAddModList", "sCellToReleaseList");

        // 1. Target cell ServingCellConfigCommon during connected handover / SCG reconfig
        String spCellCommon = extractNamedBlock(spCellScope, "spCellConfigCommon");
        if (spCellCommon != null) {
            out.targetNrPci = extractInt(P_ASN_PHYS_CELL_ID, spCellCommon);
            out.targetNrArfcn = extractInt(P_ASN_ABS_FREQ_SSB, spCellCommon);
            parseNrCommonCellConfig(spCellCommon, out);
        }

        // 2. Dedicated SIB1 delivery inside RRCReconfiguration (3GPP TS 38.331)
        String dedicatedSib1 = extractNamedBlock(spCellScope, "dedicatedSIB1-Delivery");
        if (dedicatedSib1 != null) {
            out.isNrSib1 = true;
            out.sib1Plmns.addAll(extractSib1Plmns(dedicatedSib1));
            extractSib1CellId(dedicatedSib1, out);
            if (out.tddSlotPattern == null) {
                parseNrSib1(dedicatedSib1, out);
            }
        }

        // 3. Dedicated PUCCH deltaF if present on SpCell (without triggering missing-PUCCH Ericsson hint)
        extractNrPucchDeltaF(spCellScope, out);
        parseNrDedicatedEricssonClues(spCellScope, out);

        // 4. DSS LTE CRS rate matching
        if (P_LTE_CRS.matcher(spCellScope).find()) {
            out.nrLteCrsRateMatch = true;
        }

        // 5. DL 1024QAM strictly inside pdsch-Config (never pusch-Config)
        String[] lines = spCellScope.split("\\r?\\n");
        int braceDepth = 0;

        boolean inPdschConfig = false;
        boolean pdschUsedBraces = false;
        int pdschIndent = -1;
        int pdschEntryBraceDepth = -1;

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;

            int indent = leadingIndent(line);
            int openBraces = countChar(trimmed, '{');
            int closeBraces = countChar(trimmed, '}');

            if (inPdschConfig) {
                if (pdschUsedBraces) {
                    if (braceDepth <= pdschEntryBraceDepth) {
                        inPdschConfig = false;
                        pdschUsedBraces = false;
                    }
                } else if (trimmed.startsWith("{")) {
                    pdschUsedBraces = true;
                } else if (indent <= pdschIndent && !P_PDSCH_CFG.matcher(trimmed).find()) {
                    inPdschConfig = false;
                }
            }

            if (P_PDSCH_CFG.matcher(trimmed).find()
                    && !trimmed.matches("(?i).*\\bpdsch-Config\\b\\s*(?:[:=]|->)?\\s*(?:release|null|none|absent)\\b.*")) {
                inPdschConfig = true;
                pdschUsedBraces = openBraces > closeBraces;
                pdschIndent = indent;
                pdschEntryBraceDepth = braceDepth;
            } else if (trimmed.contains("pusch-Config")
                    || trimmed.contains("pucch-Config")
                    || trimmed.contains("uplinkConfig")
                    || trimmed.contains("csi-MeasConfig")
                    || trimmed.contains("sps-Config")) {
                inPdschConfig = false;
                pdschUsedBraces = false;
            }

            if (inPdschConfig && P_MCS_1024.matcher(trimmed).find()) {
                out.dl1024Qam = true;
            }

            braceDepth += openBraces - closeBraces;
            if (inPdschConfig && pdschUsedBraces && braceDepth <= pdschEntryBraceDepth && closeBraces > 0) {
                inPdschConfig = false;
                pdschUsedBraces = false;
            }
        }
    }

    private static void parseNrDedicatedEricssonClues(String spCellScope, ParsedSignaling out) {
        if (spCellScope == null || spCellScope.isEmpty()) return;

        // 1. PDCCH DMRS scrambling IDs
        Matcher scramM = P_PDCCH_SCRAMBLING.matcher(spCellScope);
        while (scramM.find()) {
            try {
                int id = Integer.parseInt(scramM.group(1));
                if (id >= 0 && id <= 65535) {
                    out.pdcchDmrsScramblingIds.add(id);
                }
            } catch (NumberFormatException ignored) {
            }
        }

        // 2. PUSCH alpha (alpha1 full pathloss compensation vs partial alpha across all BWPs)
        java.util.List<String> alphaScopes = extractAllNamedBlocks(spCellScope, "p0-AlphaSets");
        if (alphaScopes.isEmpty()) {
            alphaScopes = extractAllNamedBlocks(spCellScope, "pusch-PowerControl");
        }
        boolean sawAlpha1 = false;
        boolean sawPartial = false;
        for (String alphaScope : alphaScopes) {
            Matcher am = P_ALPHA_VAL.matcher(alphaScope);
            while (am.find()) {
                if ("alpha1".equalsIgnoreCase(am.group(1))) {
                    sawAlpha1 = true;
                } else {
                    sawPartial = true;
                }
            }
        }
        if (sawAlpha1 && !sawPartial) {
            out.hasPuschAlpha1 = true;
        } else if (sawPartial) {
            out.hasPuschPartialAlpha = true;
        }

        // 3. SR using PUCCH resource 31 (across all BWPs)
        for (String srBlock : extractAllNamedBlocks(spCellScope, "schedulingRequestResourceToAddModList")) {
            if (P_SR_RESOURCE_31.matcher(srBlock).find()) {
                out.hasEricssonSr31 = true;
                break;
            }
        }

        // 4. PUCCH resource sets: set 0 = 0..7 and set 1 = 8..9 (across all BWPs)
        for (String resSetsBlock : extractAllNamedBlocks(spCellScope, "resourceSetToAddModList")) {
            Matcher setM = P_PUCCH_SET_ID.matcher(resSetsBlock);
            int prevEnd = -1;
            int prevId = -1;
            while (setM.find()) {
                if (prevId >= 0) {
                    String chunk = resSetsBlock.substring(prevEnd, setM.start());
                    Set<Integer> ids = extractPucchResourceListIds(chunk);
                    if (prevId == 0 && isExactRangeSet(ids, 0, 7)) out.hasEricssonPucchSet0 = true;
                    else if (prevId == 1 && isExactRangeSet(ids, 8, 9)) out.hasEricssonPucchSet1 = true;
                }
                try {
                    prevId = Integer.parseInt(setM.group(1));
                } catch (NumberFormatException e) {
                    prevId = -1;
                }
                prevEnd = setM.end();
            }
            if (prevId >= 0) {
                String chunk = resSetsBlock.substring(prevEnd);
                Set<Integer> ids = extractPucchResourceListIds(chunk);
                if (prevId == 0 && isExactRangeSet(ids, 0, 7)) out.hasEricssonPucchSet0 = true;
                else if (prevId == 1 && isExactRangeSet(ids, 8, 9)) out.hasEricssonPucchSet1 = true;
            }
        }
        if (out.hasEricssonPucchSet0 && out.hasEricssonPucchSet1) {
            out.hasEricssonPucchSets = true;
        }

        // 5. ZP-CSI-RS resource IDs: 12, 13, and >= 4 IDs in 16..23 (without 0), across all BWPs
        for (String zpBlock : extractAllNamedBlocks(spCellScope, "zp-CSI-RS-ResourceToAddModList")) {
            Matcher zpM = P_ZP_CSI_RS_ID.matcher(zpBlock);
            while (zpM.find()) {
                try {
                    out.zpCsiRsIds.add(Integer.parseInt(zpM.group(1)));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (isEricssonZpCsiRsSet(out.zpCsiRsIds)) {
            out.hasEricssonZpCsiRs = true;
        }

        // 6. Beta offsets 8 / 10 / 7 (check all betaOffsets blocks and semiStatic/dynamic spans)
        for (String betaBlock : extractAllNamedBlocks(spCellScope, "betaOffsets")) {
            Matcher bm = P_BETA_ACK1.matcher(betaBlock);
            java.util.List<Integer> starts = new java.util.ArrayList<>();
            while (bm.find()) starts.add(bm.start());
            if (starts.isEmpty()) continue;
            for (int k = 0; k < starts.size(); k++) {
                int s = starts.get(k);
                int e = (k + 1 < starts.size()) ? starts.get(k + 1) : betaBlock.length();
                String span = betaBlock.substring(s, e);
                Integer ack1 = extractInt(P_BETA_ACK1, span);
                Integer ack2 = extractInt(P_BETA_ACK2, span);
                Integer ack3 = extractInt(P_BETA_ACK3, span);
                Integer csi1 = extractInt(P_BETA_CSI1, span);
                Integer csi2 = extractInt(P_BETA_CSI2, span);
                if ((ack1 != null && ack1 == 8 && csi1 != null && csi1 == 10 && csi2 != null && csi2 == 7)
                        || (ack1 != null && ack1 == 8 && ack2 != null && ack2 == 10 && ack3 != null && ack3 == 7)) {
                    out.hasEricssonBetaOffsets = true;
                    break;
                }
            }
            if (out.hasEricssonBetaOffsets) break;
        }

        // 7. SRS config: comb2, startPosition 4, sequenceId 0 (check per srs-ResourceId if present)
        for (String srsBlock : extractAllNamedBlocks(spCellScope, "srs-ResourceToAddModList")) {
            Matcher rm = P_SRS_RES_ID.matcher(srsBlock);
            java.util.List<Integer> starts = new java.util.ArrayList<>();
            while (rm.find()) starts.add(rm.start());
            if (starts.isEmpty()) {
                if (P_SRS_COMB2.matcher(srsBlock).find()
                        && P_SRS_START4.matcher(srsBlock).find()
                        && P_SRS_SEQ0.matcher(srsBlock).find()) {
                    out.hasEricssonSrs = true;
                    break;
                }
            } else {
                for (int k = 0; k < starts.size(); k++) {
                    int s = starts.get(k);
                    int e = (k + 1 < starts.size()) ? starts.get(k + 1) : srsBlock.length();
                    String span = srsBlock.substring(s, e);
                    if (P_SRS_COMB2.matcher(span).find()
                            && P_SRS_START4.matcher(span).find()
                            && P_SRS_SEQ0.matcher(span).find()) {
                        out.hasEricssonSrs = true;
                        break;
                    }
                }
                if (out.hasEricssonSrs) break;
            }
        }

        // 8. MAC config combo: bitmask across all mac-CellGroupConfig blocks
        for (String macBlock : extractAllNamedBlocks(spCellScope, "mac-CellGroupConfig")) {
            if (P_MAC_SR_PROHIBIT_16.matcher(macBlock).find()) out.ericssonMacMask |= MAC_BIT_SR_PROHIBIT_16;
            if (P_MAC_RETX_BSR_1280.matcher(macBlock).find()) out.ericssonMacMask |= MAC_BIT_RETX_BSR_1280;
            if (P_MAC_PHR_PER_100.matcher(macBlock).find()) out.ericssonMacMask |= MAC_BIT_PHR_PER_100;
            if (P_MAC_PHR_PROH_50.matcher(macBlock).find()) out.ericssonMacMask |= MAC_BIT_PHR_PROH_50;
            if (P_MAC_PHR_PWR_DB3.matcher(macBlock).find()) out.ericssonMacMask |= MAC_BIT_PHR_PWR_DB3;
            if (P_MAC_PHR_MODE_REAL.matcher(macBlock).find()) out.ericssonMacMask |= MAC_BIT_PHR_MODE_REAL;
        }
        if (isEricssonMacMask(out.ericssonMacMask)) {
            out.hasEricssonMac = true;
        }

        // 9. Aperiodic-only CSI with timeRestrictionForChannelMeasurements=notConfigured
        for (String csiBlock : extractAllNamedBlocks(spCellScope, "csi-ReportConfigToAddModList")) {
            if (P_CSI_APERIODIC.matcher(csiBlock).find() && P_CSI_TIME_RESTR_OFF.matcher(csiBlock).find()) {
                out.hasCsiAperiodicNoTimeRestr = true;
            }
            if (P_CSI_NON_APERIODIC.matcher(csiBlock).find()) {
                out.hasCsiNonAperiodic = true;
            }
        }
        if (out.hasCsiAperiodicNoTimeRestr && !out.hasCsiNonAperiodic) {
            out.hasEricssonAperiodicCsi = true;
        }
    }

    private static Set<Integer> extractPucchResourceListIds(String chunk) {
        String resList = extractNamedBlock(chunk, "resourceList");
        if (resList == null) return null;
        // Strip header "resourceList" (preserving inline "{ 8, 9 }" on same line) and per-line "[0] :" / "PUCCH-ResourceId :"
        String cleaned = resList.replaceFirst("(?i)^[^\\r\\n]*\\bresourceList\\b\\s*(?:[:=]|->)?", "");
        cleaned = cleaned.replaceAll("(?im)^\\s*(?:\\[\\d+\\]\\s*[:=]\\s*|PUCCH-ResourceId\\s*[:=]\\s*)", "");
        Set<Integer> ids = new HashSet<>();
        Matcher m = P_INT_TOKEN.matcher(cleaned);
        while (m.find()) {
            try {
                ids.add(Integer.parseInt(m.group(1)));
            } catch (NumberFormatException ignored) {
            }
        }
        return ids.isEmpty() ? null : ids;
    }

    private static boolean isExactRangeSet(Set<Integer> ids, int min, int max) {
        if (ids == null || ids.size() != (max - min + 1)) return false;
        for (int i = min; i <= max; i++) {
            if (!ids.contains(i)) return false;
        }
        return true;
    }

    // -----------------------------------------------------------------------
    // Helpers: SIB1 PLMNs, Cell Identity, ASN.1 Block Scoping
    // -----------------------------------------------------------------------

    private static final Pattern P_MCC_HEADER = Pattern.compile("(?i)^(?:.*->\\s*)?mcc(?:$|\\s*[:={(\\[\\s])");
    private static final Pattern P_MNC_HEADER = Pattern.compile("(?i)^(?:.*->\\s*)?mnc(?:$|\\s*[:={(\\[\\s])");
    private static final Pattern P_DIGIT_LINE = Pattern.compile("^\\s*(?:\\[\\d+\\]\\s*[:=]\\s*|MCC-MNC-Digit\\s*[:=]\\s*)?(\\d)\\s*,?\\s*$");
    private static final Pattern P_SINGLE_DIGIT = Pattern.compile("\\b(\\d)\\b");

    /**
     * Ordered PLMN list from a SIB1 ({@code plmn-IdentityInfoList} for NR or
     * {@code plmn-IdentityList} inside {@code cellAccessRelatedInfo} for LTE), duplicates removed.
     * Supports NSG indented arrays, braced/inline ASN.1 dumps, trailing commas, and 3GPP omitted-MCC inheritance.
     */
    static java.util.List<String> extractSib1Plmns(String body) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (body == null || body.isEmpty()) return out;
        if (!body.contains("plmn-Identity") && !body.contains("cellAccessRelatedInfo")) {
            return out;
        }

        // Scope strictly to SIB1 public PLMN list, excluding NPN/private lists and downstream IEs
        String scope = extractNamedBlock(body, "plmn-IdentityInfoList");
        if (scope == null) {
            scope = extractNamedBlock(body, "cellAccessRelatedInfo");
        }
        if (scope == null) {
            scope = extractNamedBlock(body, "plmn-IdentityList");
        }
        if (scope == null) {
            scope = body;
        }
        scope = stripNamedBlocks(scope, "npn-IdentityInfoList");

        String[] lines = scope.split("\\r?\\n");
        String lastMcc = null;
        for (int i = 0; i < lines.length; i++) {
            String t = lines[i].trim();
            if (t.isEmpty()) continue;

            boolean isMcc = isMccLine(t);
            boolean isMnc = !isMcc && isMncLine(t);
            if (!isMcc && !isMnc) continue;

            int headerIndent = leadingIndent(lines[i]);
            StringBuilder sb = new StringBuilder();

            // Check inline digits on the same line (e.g. "mcc : { 4, 6, 0 }" or "mcc = 460")
            String afterKey = stripMccMncPrefix(t);
            if (!afterKey.isEmpty()) {
                extractInlineDigits(afterKey, sb, isMcc ? 3 : 3);
            }

            int j = i + 1;
            if (sb.length() == 0) {
                boolean insideBraces = t.contains("{") && !t.contains("}");
                while (j < lines.length) {
                    String nextLine = lines[j];
                    String nextTrim = nextLine.trim();
                    if (nextTrim.isEmpty()) {
                        j++;
                        continue;
                    }
                    if (nextTrim.equals("{")) {
                        insideBraces = true;
                        j++;
                        continue;
                    }
                    if (nextTrim.equals("}") || nextTrim.equals("},")) {
                        j++;
                        break;
                    }
                    if (!insideBraces && leadingIndent(nextLine) <= headerIndent
                            && !nextTrim.startsWith("[")) {
                        break;
                    }
                    Matcher dm = P_DIGIT_LINE.matcher(nextTrim);
                    if (dm.matches()) {
                        sb.append(dm.group(1));
                        j++;
                        continue;
                    }
                    // Handle inline brace line like "{ 4, 6, 0 }" on next line
                    if (nextTrim.startsWith("{")) {
                        extractInlineDigits(nextTrim, sb, 3);
                        j++;
                        if (nextTrim.contains("}")) break;
                        continue;
                    }
                    break;
                }
            }

            if (isMcc) {
                if (sb.length() == 3) {
                    lastMcc = sb.toString();
                }
            } else if (lastMcc != null && (sb.length() == 2 || sb.length() == 3)) {
                String plmn = lastMcc + sb;
                if (!out.contains(plmn)) {
                    out.add(plmn);
                }
            }
            i = j - 1;
        }
        return out;
    }

    private static boolean isMccLine(String trimmed) {
        if (trimmed.equalsIgnoreCase("mcc")) return true;
        if (!P_MCC_HEADER.matcher(trimmed).find()) return false;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        return !lower.contains("mcc-mnc-digit");
    }

    private static boolean isMncLine(String trimmed) {
        if (trimmed.equalsIgnoreCase("mnc")) return true;
        if (!P_MNC_HEADER.matcher(trimmed).find()) return false;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        return !lower.contains("mcc-mnc-digit");
    }

    private static String stripMccMncPrefix(String trimmed) {
        String lower = trimmed.toLowerCase(Locale.ROOT);
        int idx = lower.lastIndexOf("mcc");
        int len = 3;
        if (idx < 0) {
            idx = lower.lastIndexOf("mnc");
        }
        if (idx < 0) return "";
        return trimmed.substring(idx + len).trim();
    }

    private static void extractInlineDigits(String text, StringBuilder sb, int maxDigits) {
        // Check for compact 2-3 digit number like "= 460" or ": 01"
        String cleaned = text.replaceFirst("^[:=\\s]+", "").trim();
        if (cleaned.matches("^\\d{2,3}(?:[,}\\s].*)?$")) {
            for (int k = 0; k < cleaned.length() && sb.length() < maxDigits; k++) {
                char c = cleaned.charAt(k);
                if (c >= '0' && c <= '9') sb.append(c);
                else break;
            }
            return;
        }
        if (cleaned.contains("{") || cleaned.contains(",")) {
            Matcher m = P_SINGLE_DIGIT.matcher(cleaned);
            while (m.find() && sb.length() < maxDigits) {
                sb.append(m.group(1));
            }
        }
    }

    private static void extractSib1CellId(String body, ParsedSignaling out) {
        if (body == null || body.isEmpty()) return;

        // 1. Prefer SIB1 cellAccessRelatedInfo -> cellIdentity (exact 28-bit ECI / 36-bit NCI)
        String accessScope = extractNamedBlock(body, "cellAccessRelatedInfo");
        if (accessScope != null) {
            String rawCellId = extractGroup(P_CELL_ID_IE, accessScope);
            if (rawCellId != null) {
                Long parsedNum = parseBitStringValue(rawCellId);
                if (parsedNum != null && parsedNum > 0) {
                    out.packetCellIdNumeric = parsedNum;
                    out.packetCellId = "0x" + Long.toHexString(parsedNum);
                    return;
                }
                String norm = rawCellId.trim();
                if (!norm.isEmpty()) {
                    out.packetCellId = norm;
                    return;
                }
            }
        }

        // 2. Fallback: NR Global Cell Identity from NSG OTA packet header
        String gci = extractGroup(P_PACKET_GCI, body);
        if (gci != null && !gci.isEmpty()) {
            String norm = gci.trim().toLowerCase(Locale.ROOT);
            out.packetCellId = norm;
            try {
                if (norm.startsWith("0x")) {
                    out.packetCellIdNumeric = Long.parseUnsignedLong(norm.substring(2), 16);
                } else {
                    out.packetCellIdNumeric = Long.parseLong(norm);
                }
            } catch (NumberFormatException ignored) {
            }
        }
    }

    private static Long parseBitStringValue(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        String lower = trimmed.toLowerCase(Locale.ROOT);

        // '00010101...'B
        int quoteB = lower.indexOf("'b");
        if (quoteB > 0) {
            int firstQuote = trimmed.indexOf('\'');
            if (firstQuote >= 0 && firstQuote < quoteB) {
                String bits = trimmed.substring(firstQuote + 1, quoteB).replaceAll("\\s+", "");
                if (!bits.isEmpty() && bits.length() <= 63 && bits.matches("[01]+")) {
                    try {
                        return Long.parseLong(bits, 2);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        // '12345'H or 0x12345
        int quoteH = lower.indexOf("'h");
        if (quoteH > 0) {
            int firstQuote = trimmed.indexOf('\'');
            if (firstQuote >= 0 && firstQuote < quoteH) {
                String hex = trimmed.substring(firstQuote + 1, quoteH).replaceAll("\\s+", "");
                if (!hex.isEmpty() && hex.length() <= 16 && hex.matches("[0-9a-fA-F]+")) {
                    try {
                        return Long.parseUnsignedLong(hex, 16);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        if (lower.startsWith("0x")) {
            String hex = lower.substring(2).split("[^0-9a-f]")[0];
            if (!hex.isEmpty() && hex.length() <= 16) {
                try {
                    return Long.parseUnsignedLong(hex, 16);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        String beforeParen = trimmed;
        int parenIdx = trimmed.indexOf('(');
        if (parenIdx > 0) beforeParen = trimmed.substring(0, parenIdx).trim();
        String compact = beforeParen.replaceAll("\\s+", "");
        if (compact.length() >= 8 && compact.length() <= 63 && compact.matches("[01]+")) {
            try {
                return Long.parseLong(compact, 2);
            } catch (NumberFormatException ignored) {
            }
        }
        return null;
    }

    /**
     * Extracts the first named ASN.1 block (indentation-based, K&R brace, Allman brace,
     * or NSG {@code ->} chained header). Skips explicitly released/absent entries.
     */
    static String extractNamedBlock(String body, String fieldName) {
        java.util.List<String> all = extractAllNamedBlocks(body, fieldName);
        return all.isEmpty() ? null : all.get(0);
    }

    /**
     * Extracts all occurrences of a named ASN.1 block (indentation-based, K&R brace, Allman brace,
     * or NSG {@code ->} chained header). Skips explicitly released/absent entries.
     */
    static java.util.List<String> extractAllNamedBlocks(String body, String fieldName) {
        java.util.List<String> blocks = new java.util.ArrayList<>();
        if (body == null || body.isEmpty() || fieldName == null || fieldName.isEmpty()) return blocks;
        if (!containsIgnoreCase(body, fieldName)) return blocks;

        Pattern headerPattern = Pattern.compile(
                "(?i)(?:^|[^a-z0-9_-])" + Pattern.quote(fieldName) + "(?:$|[^a-z0-9_-])");
        Pattern emptyPattern = Pattern.compile(
                "(?i)\\b" + Pattern.quote(fieldName) + "\\b\\s*(?:[:=]|->)?\\s*(?:release|null|none|absent)\\b");

        String[] lines = body.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (!headerPattern.matcher(line).find()) continue;
            if (emptyPattern.matcher(line).find()) continue;

            int baseIndent = leadingIndent(line);
            int braceDepth = countChar(line, '{') - countChar(line, '}');
            boolean usesBraces = braceDepth > 0;
            boolean singleLineBraced = !usesBraces && line.indexOf('{') >= 0 && line.indexOf('}') > line.indexOf('{');

            StringBuilder sb = new StringBuilder(line.length() * 4);
            sb.append(line).append('\n');
            if (singleLineBraced) {
                blocks.add(sb.toString());
                continue;
            }

            boolean checkedNextForAllman = false;
            int j = i + 1;
            for (; j < lines.length; j++) {
                String next = lines[j];
                String trimmed = next.trim();
                if (trimmed.isEmpty()) {
                    sb.append('\n');
                    continue;
                }
                if (!usesBraces && !checkedNextForAllman) {
                    checkedNextForAllman = true;
                    if (trimmed.startsWith("{")) {
                        usesBraces = true;
                    }
                }
                if (usesBraces) {
                    sb.append(next).append('\n');
                    braceDepth += countChar(trimmed, '{') - countChar(trimmed, '}');
                    if (braceDepth <= 0) {
                        j++;
                        break;
                    }
                } else {
                    int ind = leadingIndent(next);
                    if (ind <= baseIndent && !trimmed.startsWith("}") && !trimmed.startsWith("]")) {
                        break;
                    }
                    sb.append(next).append('\n');
                }
            }
            blocks.add(sb.toString());
            i = j - 1;
        }
        return blocks;
    }

    /**
     * Strips all occurrences of named ASN.1 blocks (matching prefix, e.g. {@code sCellToAddModList}
     * matches {@code sCellToAddModList} and {@code sCellToAddModList-r16}).
     */
    static String stripNamedBlocks(String body, String... fieldPrefixes) {
        if (body == null || body.isEmpty() || fieldPrefixes == null || fieldPrefixes.length == 0) {
            return body;
        }
        boolean anyPresent = false;
        for (String fp : fieldPrefixes) {
            if (fp != null && containsIgnoreCase(body, fp)) {
                anyPresent = true;
                break;
            }
        }
        if (!anyPresent) return body;

        String[] lines = body.split("\\r?\\n");
        StringBuilder out = new StringBuilder(body.length());
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (matchesAnyFieldPrefix(line, fieldPrefixes)) {
                int baseIndent = leadingIndent(line);
                int braceDepth = countChar(line, '{') - countChar(line, '}');
                boolean usesBraces = braceDepth > 0;
                boolean singleLineBraced = !usesBraces && line.indexOf('{') >= 0 && line.indexOf('}') > line.indexOf('{');
                if (singleLineBraced) {
                    continue;
                }
                boolean checkedNextForAllman = false;
                int j = i + 1;
                while (j < lines.length) {
                    String next = lines[j];
                    String trimmed = next.trim();
                    if (trimmed.isEmpty()) {
                        j++;
                        continue;
                    }
                    if (!usesBraces && !checkedNextForAllman) {
                        checkedNextForAllman = true;
                        if (trimmed.startsWith("{")) {
                            usesBraces = true;
                        }
                    }
                    if (usesBraces) {
                        braceDepth += countChar(trimmed, '{') - countChar(trimmed, '}');
                        j++;
                        if (braceDepth <= 0) break;
                    } else {
                        int ind = leadingIndent(next);
                        if (ind <= baseIndent && !trimmed.startsWith("}") && !trimmed.startsWith("]")) {
                            break;
                        }
                        j++;
                    }
                }
                i = j - 1;
                continue;
            }
            out.append(line).append('\n');
        }
        return out.toString();
    }

    private static boolean matchesAnyFieldPrefix(String line, String[] prefixes) {
        String lower = line.toLowerCase(Locale.ROOT);
        for (String prefix : prefixes) {
            if (prefix == null) continue;
            String pLower = prefix.toLowerCase(Locale.ROOT);
            int idx = lower.indexOf(pLower);
            if (idx >= 0) {
                boolean leftOk = (idx == 0) || !isIdentChar(lower.charAt(idx - 1));
                int end = idx + pLower.length();
                boolean rightOk = (end == lower.length()) || !isIdentChar(lower.charAt(end)) || lower.charAt(end) == '-';
                if (leftOk && rightOk) return true;
            }
        }
        return false;
    }

    private static boolean isIdentChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_';
    }

    private static boolean containsIgnoreCase(String haystack, String needle) {
        return haystack.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT));
    }

    private static String extractPacketPlmn(String body) {
        int mccIdx = body.indexOf("mcc");
        if (mccIdx < 0) return null;
        String sub = body.substring(mccIdx, Math.min(body.length(), mccIdx + 400));
        String[] lines = sub.split("\\r?\\n");

        StringBuilder mcc = new StringBuilder();
        StringBuilder mnc = new StringBuilder();
        int mode = 0; // 1 = mcc, 2 = mnc
        int headerIndent = -1;

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            int indent = leadingIndent(line);

            if (trimmed.equals("mcc") || trimmed.startsWith("mcc ") || trimmed.startsWith("mcc:") || trimmed.startsWith("mcc{")) {
                if (mcc.length() == 0) {
                    mode = 1;
                    headerIndent = indent;
                    continue;
                }
            }
            if (trimmed.equals("mnc") || trimmed.startsWith("mnc ") || trimmed.startsWith("mnc:") || trimmed.startsWith("mnc{")) {
                if (mcc.length() == 3 && mnc.length() == 0) {
                    mode = 2;
                    headerIndent = indent;
                    continue;
                }
            }

            if (mode != 0) {
                if (indent <= headerIndent && !trimmed.startsWith("[") && !trimmed.startsWith("}")) {
                    if (mode == 2 && mnc.length() >= 2) break;
                    mode = 0;
                    continue;
                }
                if (trimmed.startsWith("[")) {
                    int colon = trimmed.indexOf(':');
                    if (colon < 0) colon = trimmed.indexOf('=');
                    if (colon >= 0) {
                        String val = trimmed.substring(colon + 1).trim();
                        if (val.length() == 1 && val.charAt(0) >= '0' && val.charAt(0) <= '9') {
                            if (mode == 1 && mcc.length() < 3) mcc.append(val.charAt(0));
                            else if (mode == 2 && mnc.length() < 3) mnc.append(val.charAt(0));
                        }
                    }
                }
            }
            if (mcc.length() == 3 && mnc.length() >= 2 && mode == 0) break;
        }

        if (mcc.length() == 3 && mnc.length() >= 2) {
            return mcc.toString() + mnc.toString();
        }
        return null;
    }

    private static Integer extractInt(Pattern p, String text) {
        Matcher m = p.matcher(text);
        if (!m.find()) return null;
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String extractGroup(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private static int leadingIndent(String line) {
        int i = 0;
        while (i < line.length()) {
            char c = line.charAt(i);
            if (c == ' ' || c == '\t') i++;
            else break;
        }
        return i;
    }

    private static final Pattern P_ASTERISK_BAR = Pattern.compile("(?m)^\\s*\\*{10,}\\s*$");
    private static final Pattern P_DECODE_FAIL = Pattern.compile(
            "(?i)(?:ASN\\.1 PER decode|Broken input stream|Incomplete frame received|Malformed message|SIB ASN\\.1 decode error|\\bDECODE_FAIL(?:URE)?\\b|\\bdecode\\s+(?:error|failed|failure)\\b)");
    private static final Pattern P_DEPTH_ERROR = Pattern.compile("(?im)^\\s*Error\\s+-?\\d+\\s+at\\s+\\d+\\s+depth\\s*:");
    private static final Pattern P_EXPLICIT_TRUNC = Pattern.compile(
            "(?im)(?:[\\[(]\\s*truncated\\s*[\\])]|^\\s*truncated\\s*$|^\\s*(?:\\.{3,}|…+)\\s*$)");
    private static final Pattern P_DANGLING_INDEX = Pattern.compile("^\\[\\d+\\]$");

    static boolean isTruncatedBody(String body) {
        if (body == null || body.isEmpty()) return false;
        if (body.contains("本功能不免费")
                || containsIgnoreCase(body, "not free or limited")
                || containsIgnoreCase(body, "please purchase")
                || containsIgnoreCase(body, "message_purchase_required")
                || P_ASTERISK_BAR.matcher(body).find()) {
            return true;
        }
        if (P_DECODE_FAIL.matcher(body).find()
                || P_DEPTH_ERROR.matcher(body).find()
                || P_EXPLICIT_TRUNC.matcher(body).find()) {
            return true;
        }
        int curly = 0;
        int square = 0;
        int paren = 0;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '{') curly++;
            else if (c == '}' && --curly < 0) return true;
            else if (c == '[') square++;
            else if (c == ']' && --square < 0) return true;
            else if (c == '(') paren++;
            else if (c == ')' && --paren < 0) return true;
        }
        if (curly != 0 || square != 0 || paren != 0) return true;

        int end = body.length();
        while (end > 0 && Character.isWhitespace(body.charAt(end - 1))) {
            end--;
        }
        if (end == 0) return false;
        int lineStart = body.lastIndexOf('\n', end - 1) + 1;
        String lastLine = body.substring(lineStart, end).trim();
        if (lastLine.endsWith("->")
                || lastLine.endsWith(":")
                || lastLine.endsWith("=")
                || lastLine.endsWith(",")
                || lastLine.endsWith("…")) {
            return true;
        }
        if (lastLine.equalsIgnoreCase("mcc") || lastLine.equalsIgnoreCase("mnc")) {
            return true;
        }
        return P_DANGLING_INDEX.matcher(lastLine).matches();
    }

    static ParsedSignaling truncatedOf(ParsedSignaling src) {
        ParsedSignaling out = new ParsedSignaling();
        out.isTruncated = true;
        if (src != null) {
            out.isNrPacket = src.isNrPacket;
            out.isLtePacket = src.isLtePacket;
            out.packetPci = src.packetPci;
            out.packetFrequency = src.packetFrequency;
            out.packetPlmn = src.packetPlmn;
            out.packetCellId = src.packetCellId;
            out.packetCellIdNumeric = src.packetCellIdNumeric;
        }
        return out;
    }

    private static int countChar(String s, char ch) {
        int count = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == ch) count++;
        }
        return count;
    }
}
