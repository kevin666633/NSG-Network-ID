package com.nsgmod.networkid;

import com.nsgmod.networkid.SignalingModels.BetaOffsetGroup;
import com.nsgmod.networkid.SignalingModels.BwpPdschConfig;
import com.nsgmod.networkid.SignalingModels.BwpPucchConfig;
import com.nsgmod.networkid.SignalingModels.BwpPuschConfig;
import com.nsgmod.networkid.SignalingModels.CellGroupType;
import com.nsgmod.networkid.SignalingModels.Direction;
import com.nsgmod.networkid.SignalingModels.MacConfigSlice;
import com.nsgmod.networkid.SignalingModels.NzpCsiRsEntry;
import com.nsgmod.networkid.SignalingModels.RedCapInfo;
import com.nsgmod.networkid.SignalingModels.SCellDelta;
import com.nsgmod.networkid.SignalingModels.SrsResourceEntry;
import com.nsgmod.networkid.SignalingModels.TddInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java parser for decoded LTE/NR RRC signaling messages in NSG.
 *
 * <p>Validates PCI and frequency ranges independently, enforces DL/UL PDU direction filtering,
 * preserves CellGroup / BWP / SCell scopes, extracts explicit release states and 7-slot
 * BetaOffsets, and excludes shared srs-SwitchingTimeRequest and uplinkTxSwitchRequest-r16
 * inquiries from vendor fingerprints.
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
        public Direction direction = Direction.UNKNOWN;
        public String msgTypeLabel = "未知";
        public boolean isTruncated;

        // Packet header metadata (NSG OTA packet headers)
        public boolean isNrPacket;
        public boolean isLtePacket;
        public Integer rawPacketPci;
        public boolean packetPciInvalid;
        public Integer rawPacketFrequency;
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
        /** Low-confidence PUSCH/PUCCH hoppingId candidate (never treated directly as physical PCI). */
        public Integer hoppingIdCandidate;
        public boolean isStandaloneLteUeCapEnquiry;
        /** PLMNs in order of appearance in SIB1 plmn-IdentityInfoList / plmn-IdentityList (e.g. "46000"). */
        public final List<String> sib1Plmns = new ArrayList<>();

        // LTE SIB2
        public int[] lteDeltaFPucch; // length 5: Format1, Format1b, Format2, Format2a, Format2b
        public String lteVendor;
        public boolean lteMbsfnPresent;

        // NR SIB1 / spCellConfigCommon vendor & configuration clues
        public boolean isNrSib1;
    /** 1.3.0: top-level, non-truncated SIB1 carrying both cellAccessRelatedInfo and servingCellConfigCommon. */
    public boolean sib1Complete;
        public Integer p0Nominal;
        public Integer p0NominalWithGrant;
        public Integer msg1FrequencyStart;
        public boolean hasSib1Sul;
        /** 1.3.0: actual SUL band broadcast inside SIB1 supplementaryUplink (never from UECapabilityEnquiry). */
        public Integer sib1SulBand;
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

        // NR RRC Setup / Resume / Reconfig flags & legacy aggregate fields (computed from scoped configs)
        public boolean isNrRrcSetup;
        public boolean isNrRrcResume;
        public boolean isNrRrcReconfig;
        public Integer[] nrPucchDeltaF; // length 5: f0..f4 (nullable elements)
        public boolean hasAnyNrPucchDeltaF;
        public boolean rrcSetupMissingPucchPowerControl;
        public boolean rrcSetupHasDirectRlfTimers;
        public Integer scgSpCellServCellIndex;
        public boolean scgReleased;

        // Scoped CellGroup / BWP / SCell / Resource configurations (new 1.3.0)
        public final List<BwpPucchConfig> bwpPucchConfigs = new ArrayList<>();
        public final List<BwpPuschConfig> bwpPuschConfigs = new ArrayList<>();
        public final List<BwpPdschConfig> bwpPdschConfigs = new ArrayList<>();
        public final List<SrsResourceEntry> srsResources = new ArrayList<>();
        public final List<NzpCsiRsEntry> nzpCsiRsEntries = new ArrayList<>();
        public final List<MacConfigSlice> macConfigs = new ArrayList<>();
        public final List<SCellDelta> scellDeltas = new ArrayList<>();

        // NR dedicated clues (legacy aggregates, strictly populated from SpCell/CellGroup scope)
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

        // Other 5G features & rich capabilities
        public HsrStatus hsrStatus = HsrStatus.NONE;
        public boolean hsrUnrestricted;
        public String hsrEvidenceDetail;
        public String tddSlotPattern;
        public String tddSlotDetail;
        public TddInfo tddInfo;
        /** True when a complete servingCellConfigCommon / spCellConfigCommon omits TDD config (FDD cell). */
        public boolean explicitFdd;
        public String redCapStatus;
        public RedCapInfo redCapInfo;
        public Integer ssbBeamCount;
        public boolean nrFreqShift7p5;
        public boolean nrLteCrsRateMatch;
        public boolean primaryLteCrsSetup;
        public boolean primaryLteCrsRelease;
        public boolean dl1024Qam;

        public boolean hasAnySignal() {
            return kind != MessageKind.UNKNOWN
                    || !sib1Plmns.isEmpty()
                    || packetCellId != null
                    || targetNrPci != null
                    || hoppingIdCandidate != null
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
                    || rrcSetupHasDirectRlfTimers
                    || scgSpCellServCellIndex != null
                    || scgReleased
                    || !bwpPucchConfigs.isEmpty()
                    || !bwpPuschConfigs.isEmpty()
                    || !bwpPdschConfigs.isEmpty()
                    || !srsResources.isEmpty()
                    || !nzpCsiRsEntries.isEmpty()
                    || !macConfigs.isEmpty()
                    || !scellDeltas.isEmpty()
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
                    || primaryLteCrsSetup
                    || primaryLteCrsRelease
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
    private static final Pattern P_PACKET_PCI  = Pattern.compile("(?im)^\\s*Physical Cell Id\\s*[:=]\\s*(-?\\d+)");
    private static final Pattern P_PACKET_FREQ = Pattern.compile("(?im)^\\s*Frequency\\s*[:=]\\s*(-?\\d+)");
    private static final Pattern P_PACKET_GCI  = Pattern.compile("(?im)^\\s*NR Global Cell Identity\\s*[:=]\\s*(0x[0-9a-f]+|\\d+)");
    private static final Pattern P_CELL_ID_IE  = Pattern.compile("(?i)\\bcellIdentity\\b\\s*(?:[:=]\\s*|\\s+)([^\r\n,}\\]]+)");
    private static final Pattern P_ASN_PHYS_CELL_ID = Pattern.compile("(?i)\\bphysCellId\\b\\s*(?:[:=]\\s*|\\s+)(-?\\d+)");
    private static final Pattern P_ASN_ABS_FREQ_SSB = Pattern.compile("(?i)\\babsoluteFrequencySSB\\b\\s*(?:[:=]\\s*|\\s+)(-?\\d+)");

    // Direction & exact PDU boundary patterns
    private static final Pattern P_PDU_UL = Pattern.compile("(?im)(?:^|\\b)Pdu Number\\s*[:=]\\s*UL_(?:DCCH|CCCH)\\b|\\bul-(?:dcch|ccch)\\s*->");
    private static final Pattern P_PDU_DL = Pattern.compile("(?im)(?:^|\\b)Pdu Number\\s*[:=]\\s*(?:BCCH_DL_SCH|DL_(?:DCCH|CCCH)|PCCH|BCCH_BCH)\\b|\\b(?:bcch-dl-sch|dl-dcch|dl-ccch)\\s*->");
    private static final Pattern P_UL_MSG_BODY = Pattern.compile(
            "(?i)\\b(?:rrc(?:Connection)?ReconfigurationComplete|rrc(?:Connection)?SetupComplete|rrc(?:Connection)?ResumeComplete"
                    + "|rrc(?:Connection)?SetupRequest|rrc(?:Connection)?ResumeRequest|rrc(?:Connection)?ReestablishmentRequest|rrc(?:Connection)?Request"
                    + "|ueCapabilityInformation|measurementReport|ulInformationTransfer|securityModeComplete|counterCheckResponse)\\b");
    private static final Pattern P_DL_TERMINATE_BODY = Pattern.compile(
            "(?i)\\b(?:rrc(?:Connection)?Reject|rrc(?:Connection)?Release|paging|securityModeCommand|counterCheck)\\b");
    private static final Pattern P_TITLE_NON_CONFIG = Pattern.compile(
            "(?i)(?:\\bul[-_](?:dcch|ccch)\\b|complete|request|reject|release|capabilityinfo|capability\\s+info|informationtransfer|information\\s+transfer|measurement|paging|securitymode|countercheck)");
    private static final Pattern P_NR_RECONFIG_IE = Pattern.compile("(?i)\\brrcReconfiguration\\b(?!Complete)");
    private static final Pattern P_NR_SETUP_IE = Pattern.compile("(?i)\\brrcSetup\\b(?!Complete|Request|Reject)");
    private static final Pattern P_NR_RESUME_IE = Pattern.compile("(?i)\\brrcResume\\b(?!Complete|Request|Reject)");
    private static final Pattern P_UE_CAP_ENQ_IE = Pattern.compile("(?i)\\bueCapabilityEnquiry\\b");

    // LTE deltaFList-PUCCH patterns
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
    private static final Pattern P_SUL_BAND_IND = Pattern.compile("(?i)\\b(?:freqBandIndicatorNR|bandNR)(?:-r\\d+)?\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_RANAC      = Pattern.compile("(?i)\\branac\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_IMS_EMERG  = Pattern.compile("(?i)\\bims-EmergencySupport\\b\\s*(?:[:=]\\s*|\\s+)(?:true|1)\\b");
    private static final Pattern P_USE_FULL_RESUME_ID = Pattern.compile("(?i)\\buseFullResumeID\\b\\s*(?:[:=]\\s*|\\s+)(?:true|1)\\b");
    private static final Pattern P_HSR_FLAG   = Pattern.compile("(?i)\\bhighSpeedMeasFlag-r16\\b\\s*(?:[:=]\\s*|\\s+)(?:true|1)\\b");
    private static final Pattern P_RESTRICTED = Pattern.compile("(?i)\\brestrictedSetConfig\\b\\s*(?:[:=]\\s*|\\s+)(restrictedSetTypeA|restrictedSetTypeB|unrestrictedSet)\\b");
    private static final Pattern P_FREQ_7P5   = Pattern.compile("(?i)\\bfrequencyShift7p5khz\\b\\s*(?:[:=]\\s*|\\s+)(?:true|1)\\b");
    private static final Pattern P_LTE_CRS_SETUP = Pattern.compile("(?i)\\blte-CRS-ToMatchAround\\b(?!\\s*(?:[:=]|->)?\\s*(?:release|null|none|absent)\\b)");
    private static final Pattern P_LTE_CRS_RELEASE = Pattern.compile("(?i)\\blte-CRS-ToMatchAround\\b\\s*(?:[:=]|->)\\s*release\\b");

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

    // UE Capability Enquiry patterns
    private static final Pattern P_BAND_NR       = Pattern.compile("(?i)\\bbandNR(?:-r\\d+)?\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_MAX_CARRIERS  = Pattern.compile("(?i)\\bmaxCarriersRequested(?:DL|UL)\\b");
    private static final Pattern P_OMIT_ENDC     = Pattern.compile("(?i)\\bomitEN-DC\\b\\s*(?:[:=]\\s*|\\s+)(?:true|1)\\b");
    private static final Pattern P_RRC_SEG       = Pattern.compile("(?i)\\brrc-SegAllowed-r16\\b(?!\\s*(?:[:=]|->)?\\s*(?:false|0|absent|null|none)\\b)");

    // Scoped NR dedicated / BWP / SCell / CSI-RS / MAC patterns
    private static final Pattern P_BWP_ID             = Pattern.compile("(?i)\\bbwp-Id\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_NR_DELTAF          = Pattern.compile("(?i)\\bdeltaF-PUCCH-f([0-4])\\b\\s*(?:[:=]\\s*|\\s+)(-?\\d+)");
    private static final Pattern P_PUCCH_CFG_ACTIVE   = Pattern.compile("(?i)\\bpucch-Config\\b(?!\\s*(?:[:=]|->)?\\s*(?:release|null|none|absent)\\b)");
    private static final Pattern P_PUCCH_PC_ACTIVE    = Pattern.compile("(?i)\\bpucch-PowerControl\\b(?!\\s*(?:[:=]|->)?\\s*(?:release|null|none|absent)\\b)");
    private static final Pattern P_MCS_1024           = Pattern.compile("(?i)\\bmcs-Table(?:-r17)?\\b\\s*(?:[:=]\\s*|\\s+)qam1024\\b");
    private static final Pattern P_PDCCH_SCRAMBLING   = Pattern.compile("(?i)\\bpdcch-DMRS-ScramblingID\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_ALPHA_VAL          = Pattern.compile("(?i)\\balpha\\b\\s*(?:[:=]\\s*|\\s+)(alpha(?:0[4-9]|0|1))\\b");
    private static final Pattern P_TPC_DISABLED       = Pattern.compile("(?i)\\btpc-Accumulation\\b\\s*(?:[:=]|->)?\\s*disabled\\b");
    private static final Pattern P_HOPPING_ID         = Pattern.compile("(?i)\\bhoppingId\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_SR_RESOURCE        = Pattern.compile("(?i)\\bresource\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_PUCCH_SET_ID       = Pattern.compile("(?i)\\bpucch-ResourceSetId\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_INT_TOKEN          = Pattern.compile("\\b(\\d+)\\b");
    private static final Pattern P_ZP_CSI_RS_ID       = Pattern.compile("(?i)\\bzp-CSI-RS-ResourceId\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_NZP_CSI_RS_ID      = Pattern.compile("(?i)\\bnzp-CSI-RS-ResourceId\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_NZP_SCRAMBLING_ID  = Pattern.compile("(?i)\\bscramblingID\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_DMRS_TYPE2         = Pattern.compile("(?i)\\bdmrs-Type\\b\\s*(?:[:=]\\s*|\\s+)type2\\b");
    private static final Pattern P_DMRS_LEN2          = Pattern.compile("(?i)\\bmaxLength\\b\\s*(?:[:=]\\s*|\\s+)len2\\b");
    private static final Pattern P_BETA_ACK1          = Pattern.compile("(?i)\\bbetaOffsetACK-Index1\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_BETA_ACK2          = Pattern.compile("(?i)\\bbetaOffsetACK-Index2\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_BETA_ACK3          = Pattern.compile("(?i)\\bbetaOffsetACK-Index3\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_BETA_CSI1_1        = Pattern.compile("(?i)\\bbetaOffsetCSI-Part1-Index1\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_BETA_CSI1_2        = Pattern.compile("(?i)\\bbetaOffsetCSI-Part1-Index2\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_BETA_CSI2_1        = Pattern.compile("(?i)\\bbetaOffsetCSI-Part2-Index1\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_BETA_CSI2_2        = Pattern.compile("(?i)\\bbetaOffsetCSI-Part2-Index2\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_SRS_COMB2          = Pattern.compile("(?i)\\btransmissionComb\\b[\\s\\S]{0,80}?\\bn2\\b");
    private static final Pattern P_SRS_START4         = Pattern.compile("(?i)\\bstartPosition\\b\\s*(?:[:=]\\s*|\\s+)4\\b");
    private static final Pattern P_SRS_SEQ0           = Pattern.compile("(?i)\\bsequenceId\\b\\s*(?:[:=]\\s*|\\s+)0\\b");
    private static final Pattern P_SRS_RES_ID         = Pattern.compile("(?i)\\bsrs-ResourceId\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_MAC_SR_PROHIBIT    = Pattern.compile("(?i)\\bsr-ProhibitTimer\\b\\s*(?:[:=]\\s*|\\s+)(ms\\d+)\\b");
    private static final Pattern P_MAC_RETX_BSR       = Pattern.compile("(?i)\\bretxBSR-Timer\\b\\s*(?:[:=]\\s*|\\s+)(sf\\d+)\\b");
    private static final Pattern P_MAC_PHR_PER        = Pattern.compile("(?i)\\bphr-PeriodicTimer\\b\\s*(?:[:=]\\s*|\\s+)(sf\\d+)\\b");
    private static final Pattern P_MAC_PHR_PROH       = Pattern.compile("(?i)\\bphr-ProhibitTimer\\b\\s*(?:[:=]\\s*|\\s+)(sf\\d+)\\b");
    private static final Pattern P_MAC_PHR_PWR        = Pattern.compile("(?i)\\bphr-Tx-PowerFactorChange\\b\\s*(?:[:=]\\s*|\\s+)(dB\\d+)\\b");
    private static final Pattern P_MAC_PHR_MODE       = Pattern.compile("(?i)\\bphr-ModeOtherCG\\b\\s*(?:[:=]\\s*|\\s+)(real|virtual)\\b");
    private static final Pattern P_CSI_APERIODIC      = Pattern.compile("(?i)\\baperiodic\\b");
    private static final Pattern P_CSI_NON_APERIODIC  = Pattern.compile("(?i)\\b(?:periodic|semiPersistentOnPUCCH|semiPersistentOnPUSCH)\\b");
    private static final Pattern P_CSI_TIME_RESTR_OFF = Pattern.compile("(?i)\\btimeRestrictionForChannelMeasurements\\b\\s*(?:[:=]\\s*|\\s+)notConfigured\\b");
    private static final Pattern P_RLF_TIMERS_ACTIVE  = Pattern.compile("(?i)\\brlf-TimersAndConstants\\b(?!\\s*(?:[:=]|->)?\\s*(?:release|null|none|absent)\\b)");
    private static final Pattern P_SCELL_INDEX        = Pattern.compile("(?i)\\bsCellIndex\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_SERV_CELL_INDEX    = Pattern.compile("(?i)\\bservCellIndex\\b\\s*(?:[:=]\\s*|\\s+)(\\d+)");
    private static final Pattern P_SCG_RELEASE        = Pattern.compile("(?i)\\b(?:secondaryCellGroup|nr-SecondaryCellGroupConfig(?:-r\\d+)?)\\b\\s*(?:[:=]|->)\\s*(?:release|null|none|absent)\\b");
    private static final Pattern P_PDSCH_CFG          = Pattern.compile("(?i)\\bpdsch-Config\\b");

    private static final Pattern P_BIN_DIGITS    = Pattern.compile("([01][01\\s]{3,})");
    private static final Pattern P_HEX_BARE      = Pattern.compile("(?i)\\b([0-9a-f]{1,16})\\b");

    public static ParsedSignaling parse(String title, String body) {
        ParsedSignaling out = new ParsedSignaling();
        if (body == null || body.isEmpty()) {
            return out;
        }

        String safeTitle = title == null ? "" : title.trim();

        out.rawPacketPci = extractInt(P_PACKET_PCI, body);
        out.rawPacketFrequency = extractInt(P_PACKET_FREQ, body);
        out.packetPlmn = extractPacketPlmn(body);

        // Direction detection BEFORE message classification so UL completes/requests never count as DL
        boolean hasUlMarker = P_PDU_UL.matcher(body).find()
                || P_UL_MSG_BODY.matcher(body).find()
                || P_TITLE_NON_CONFIG.matcher(safeTitle).find();
        boolean hasDlTerminate = P_DL_TERMINATE_BODY.matcher(body).find() && !P_NR_RECONFIG_IE.matcher(body).find()
                && !P_NR_SETUP_IE.matcher(body).find() && !P_NR_RESUME_IE.matcher(body).find();

        if (hasUlMarker || (P_PDU_UL.matcher(body).find() && !P_PDU_DL.matcher(body).find())) {
            out.direction = Direction.UPLINK;
            out.msgTypeLabel = detectMessageTypeLabel(safeTitle, body, out.direction);
            classifyPacketRatHeader(safeTitle, body, out, false, false, false, false, false, false);
            validateHeaderIds(out);
            return out;
        }
        if (hasDlTerminate) {
            out.direction = P_PDU_DL.matcher(body).find() ? Direction.DOWNLINK : Direction.UNKNOWN;
            out.msgTypeLabel = detectMessageTypeLabel(safeTitle, body, out.direction);
            classifyPacketRatHeader(safeTitle, body, out, false, false, false, false, false, false);
            validateHeaderIds(out);
            return out;
        }

        boolean hasLteDeltaF = containsIgnoreCase(body, "deltaFList-PUCCH") || containsIgnoreCase(body, "deltaF-PUCCH-Format1");
        boolean hasLteMbsfn = P_MBSFN_LIST.matcher(body).find();
        boolean isRrcReconfigEnvelope = isRrcReconfigEnvelope(safeTitle, body);
        boolean isLteSib1 = !isRrcReconfigEnvelope && isLteSib1Message(safeTitle, body);
        boolean isNrSib1 = !isRrcReconfigEnvelope && !isLteSib1 && isNrSib1Message(safeTitle, body);
        boolean isUeCap = isUeCapabilityEnquiry(safeTitle, body);
        boolean isNrRrcSetup = !isRrcReconfigEnvelope && isNrRrcSetupMessage(safeTitle, body);
        boolean isNrRrcResume = !isRrcReconfigEnvelope && !isNrRrcSetup && isNrRrcResumeMessage(safeTitle, body);
        boolean isNrReconfig = isNrRrcReconfigMessage(safeTitle, body, isRrcReconfigEnvelope, isNrSib1);

        if (isUeCap && !isUeCapabilityEnquiryForNr(body)) {
            // Standalone LTE UE Capability Enquiry (eutra only): do NOT count as NR
            out.isStandaloneLteUeCapEnquiry = true;
            isUeCap = false;
        }

        if (isTruncatedBody(body)) {
            out.isTruncated = true;
            out.direction = P_PDU_DL.matcher(body).find() ? Direction.DOWNLINK : Direction.UNKNOWN;
            out.msgTypeLabel = detectMessageTypeLabel(safeTitle, body, out.direction);
            classifyPacketRatHeader(safeTitle, body, out, isLteSib1, hasLteDeltaF, isNrSib1, isUeCap,
                    isNrRrcSetup || isNrRrcResume, isNrReconfig);
            validateHeaderIds(out);
            return out;
        }

        out.direction = (P_PDU_DL.matcher(body).find() || isLteSib1 || hasLteDeltaF || isNrSib1
                || isUeCap || isNrRrcSetup || isNrRrcResume || isNrReconfig)
                ? Direction.DOWNLINK : Direction.UNKNOWN;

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
                out.sib1Complete = !isNrReconfig
                        && body.contains("cellAccessRelatedInfo")
                        && body.contains("servingCellConfigCommon");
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
            out.msgTypeLabel = "RRCSetup";
            parseNrDedicatedContainer(body, out, true, false);
        } else if (isNrRrcResume) {
            if (out.kind == MessageKind.UNKNOWN) out.kind = MessageKind.NR_RRC_SETUP;
            out.isNrRrcResume = true;
            out.msgTypeLabel = "RRCResume";
            parseNrDedicatedContainer(body, out, false, false);
        }

        if (isNrReconfig) {
            if (out.kind == MessageKind.UNKNOWN) out.kind = MessageKind.NR_RRC_RECONFIG;
            out.isNrRrcReconfig = true;
            out.msgTypeLabel = "RRCReconfiguration";
            parseNrRrcReconfig(body, out);
        }

        if ("未知".equals(out.msgTypeLabel)) {
            out.msgTypeLabel = detectMessageTypeLabel(safeTitle, body, out.direction);
        }

        classifyPacketRatHeader(safeTitle, body, out, isLteSib1,
                out.kind == MessageKind.LTE_SIB2 || hasLteDeltaF || out.isStandaloneLteUeCapEnquiry,
                isNrSib1, isUeCap, isNrRrcSetup || isNrRrcResume, isNrReconfig);

        if ((out.packetPlmn == null || out.packetPlmn.isEmpty()) && !out.sib1Plmns.isEmpty()) {
            out.packetPlmn = out.sib1Plmns.get(0);
        }

        validateHeaderIds(out);
        syncLegacyAggregates(out);
        return out;
    }

    private static void classifyPacketRatHeader(String safeTitle, String body, ParsedSignaling out,
                                                boolean isLteSib1, boolean hasLteMsg,
                                                boolean isNrSib1, boolean isUeCap,
                                                boolean isNrSetupOrResume, boolean isNrReconfig) {
        String lowerTitle = safeTitle.toLowerCase(Locale.ROOT);
        out.isNrPacket = body.contains("NR5G")
                || isNrSib1 || isUeCap || isNrSetupOrResume || isNrReconfig
                || lowerTitle.contains("nr5g") || lowerTitle.contains("nr-rrc") || lowerTitle.contains("nr rrc");
        out.isLtePacket = body.contains("LTE RRC")
                || body.contains("LTE-RRC")
                || body.contains("LTE_")
                || body.contains("rrcConnectionSetup")
                || body.contains("rrcConnectionReconfiguration")
                || body.contains("RRCConnectionReconfiguration")
                || isLteSib1
                || hasLteMsg
                || (lowerTitle.contains("lte") && !out.isNrPacket);
    }

    private static void validateHeaderIds(ParsedSignaling out) {
        boolean pureLte = out.isLtePacket && !out.isNrPacket;
        if (out.rawPacketPci != null) {
            boolean validPci = pureLte
                    ? BandUtils.isValidLtePci(out.rawPacketPci)
                    : BandUtils.isValidNrPci(out.rawPacketPci);
            if (validPci) {
                out.packetPci = out.rawPacketPci;
                out.packetPciInvalid = false;
            } else {
                out.packetPci = null;
                out.packetPciInvalid = true;
            }
        }
        if (out.rawPacketFrequency != null) {
            boolean validFreq = pureLte
                    ? BandUtils.isValidLteEarfcn(out.rawPacketFrequency)
                    : BandUtils.isValidNrArfcn(out.rawPacketFrequency);
            // Independent validation: NEVER discard valid frequency solely because PCI is 65535/invalid
            out.packetFrequency = validFreq ? out.rawPacketFrequency : null;
        }
        if (out.targetNrPci != null && !BandUtils.isValidNrPci(out.targetNrPci)) {
            out.targetNrPci = null;
        }
        if (out.targetNrArfcn != null && !BandUtils.isValidNrArfcn(out.targetNrArfcn)) {
            out.targetNrArfcn = null;
        }
        if (out.hoppingIdCandidate != null && !BandUtils.isValidNrPci(out.hoppingIdCandidate)) {
            out.hoppingIdCandidate = null;
        }
    }

    private static String detectMessageTypeLabel(String title, String body, Direction dir) {
        if (P_NR_RECONFIG_IE.matcher(body).find() || containsIgnoreCase(title, "RRCReconfiguration")) {
            return dir == Direction.UPLINK ? "RRCReconfigurationComplete" : "RRCReconfiguration";
        }
        if (P_NR_SETUP_IE.matcher(body).find() || containsIgnoreCase(title, "RRCSetup")) {
            return dir == Direction.UPLINK ? "RRCSetupComplete" : "RRCSetup";
        }
        if (P_NR_RESUME_IE.matcher(body).find() || containsIgnoreCase(title, "RRCResume")) {
            return dir == Direction.UPLINK ? "RRCResumeComplete" : "RRCResume";
        }
        if (P_UE_CAP_ENQ_IE.matcher(body).find() || containsIgnoreCase(title, "UECapabilityEnquiry")) {
            return "UECapabilityEnquiry";
        }
        if (containsIgnoreCase(body, "systemInformationBlockType1") || containsIgnoreCase(title, "SIB1")) {
            return body.contains("LTE") && !body.contains("NR5G") ? "LTE SIB1" : "SIB1";
        }
        if (containsIgnoreCase(body, "deltaFList-PUCCH") || containsIgnoreCase(title, "SIB2")) {
            return "LTE SIB2";
        }
        return title != null && !title.isEmpty() ? title : "未知";
    }

    private static boolean isRrcReconfigEnvelope(String title, String body) {
        String lowerTitle = title.toLowerCase(Locale.ROOT);
        if (P_TITLE_NON_CONFIG.matcher(lowerTitle).find()) {
            return false;
        }
        return P_NR_RECONFIG_IE.matcher(body).find()
                || body.contains("rrcConnectionReconfiguration") && !body.contains("rrcConnectionReconfigurationComplete")
                || body.contains("RRCConnectionReconfiguration") && !body.contains("RRCConnectionReconfigurationComplete")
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
        if (containsIgnoreCase(body, "ueCapabilityInformation") || lowerTitle.contains("capabilityinfo")) {
            return false;
        }
        return P_UE_CAP_ENQ_IE.matcher(body).find()
                || body.contains("UE-CapabilityRequestFilterNR")
                || body.contains("frequencyBandListFilter")
                || (lowerTitle.contains("uecapabilityenquiry") && body.contains("bandNR"));
    }

    private static boolean isUeCapabilityEnquiryForNr(String body) {
        if (body.contains("UE-CapabilityRequestFilterNR")
                || body.contains("frequencyBandListFilter")
                || containsIgnoreCase(body, "bandNR")
                || containsIgnoreCase(body, "maxCarriersRequested")
                || containsIgnoreCase(body, "omitEN-DC")
                || containsIgnoreCase(body, "rrc-SegAllowed")) {
            return true;
        }
        if (body.contains("NR5G")) {
            return true;
        }
        // Check explicit rat-Type / capabilityRequest NR vs pure LTE [0] : eutra
        return Pattern.compile("(?i)\\b(?:eutra-nr|rat-Type\\s*[:=]?\\s*nr|\\[\\d+\\]\\s*[:=]\\s*nr)\\b").matcher(body).find();
    }

    private static boolean isNrRrcSetupMessage(String title, String body) {
        if (body.contains("rrcConnectionSetup") && !body.contains("masterCellGroup")) {
            return false;
        }
        String lowerTitle = title.toLowerCase(Locale.ROOT);
        if (P_TITLE_NON_CONFIG.matcher(lowerTitle).find()) {
            return false;
        }
        return P_NR_SETUP_IE.matcher(body).find() || lowerTitle.contains("rrcsetup");
    }

    private static boolean isNrRrcResumeMessage(String title, String body) {
        if (body.contains("rrcConnectionResume") && !body.contains("masterCellGroup")) {
            return false;
        }
        String lowerTitle = title.toLowerCase(Locale.ROOT);
        if (P_TITLE_NON_CONFIG.matcher(lowerTitle).find()) {
            return false;
        }
        return P_NR_RESUME_IE.matcher(body).find() || lowerTitle.contains("rrcresume");
    }

    private static boolean isNrRrcReconfigMessage(String title, String body,
                                                  boolean isEnvelope, boolean isNrSib1) {
        String lowerTitle = title.toLowerCase(Locale.ROOT);
        if (P_TITLE_NON_CONFIG.matcher(lowerTitle).find()) {
            return false;
        }
        if (P_NR_RECONFIG_IE.matcher(body).find() || lowerTitle.contains("rrcreconfiguration")) {
            return true;
        }
        if (isEnvelope) {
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
            if ("未知".equals(out.msgTypeLabel)) out.msgTypeLabel = "LTE SIB2";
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
    // 2. NR SIB1 & ServingCellConfigCommon
    // -----------------------------------------------------------------------

    private static void parseNrSib1(String body, ParsedSignaling out) {
        if ("未知".equals(out.msgTypeLabel)) out.msgTypeLabel = "SIB1";
        out.hasRanac = P_RANAC.matcher(body).find();
        out.imsEmergencySupport = P_IMS_EMERG.matcher(body).find();
        if (P_USE_FULL_RESUME_ID.matcher(body).find()) {
            out.useFullResumeId = true;
        }
        parseRedCap(body, out);

        String commonScope = extractNamedBlock(body, "servingCellConfigCommon");
        if (commonScope == null) {
            commonScope = body;
        }
        parseNrCommonCellConfig(commonScope, out);

        if (out.hsrStatus != HsrStatus.CONFIRMED && P_HSR_FLAG.matcher(body).find()) {
            out.hsrStatus = HsrStatus.CONFIRMED;
            out.hsrEvidenceDetail = appendHsrDetail(out.hsrEvidenceDetail, "highSpeedMeasFlag-r16=true");
        }
        if (!out.hasSib1Sul && P_SIB1_SUL.matcher(body).find()) {
            out.hasSib1Sul = true;
        }
        if (out.hasSib1Sul && out.sib1SulBand == null) {
            out.sib1SulBand = extractSib1SulBand(body);
        }
        checkLteCrs(body, out);
    }

    private static Integer extractSib1SulBand(String body) {
        String sulBlock = extractNamedBlock(body, "supplementaryUplink");
        if (sulBlock == null) return null;
        Integer band = extractInt(P_SUL_BAND_IND, sulBlock);
        return (band != null && band > 0 && band <= 512) ? band : null;
    }

    private static void checkLteCrs(String scope, ParsedSignaling out) {
        if (P_LTE_CRS_RELEASE.matcher(scope).find()) {
            out.primaryLteCrsRelease = true;
        }
        if (P_LTE_CRS_SETUP.matcher(scope).find()) {
            out.primaryLteCrsSetup = true;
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
        if (P_SIB1_SUL.matcher(scope).find()) {
            out.hasSib1Sul = true;
            if (out.sib1SulBand == null) {
                out.sib1SulBand = extractSib1SulBand(scope);
            }
        }

        if (P_HSR_FLAG.matcher(scope).find()) {
            out.hsrStatus = HsrStatus.CONFIRMED;
            out.hsrEvidenceDetail = appendHsrDetail(out.hsrEvidenceDetail, "highSpeedMeasFlag-r16=true");
        }
        Matcher rm = P_RESTRICTED.matcher(scope);
        while (rm.find()) {
            String val = rm.group(1);
            if (val != null) {
                out.hsrEvidenceDetail = appendHsrDetail(out.hsrEvidenceDetail, "restrictedSetConfig=" + val);
                if ("unrestrictedSet".equalsIgnoreCase(val)) {
                    out.hsrUnrestricted = true;
                } else if (out.hsrStatus == HsrStatus.NONE) {
                    out.hsrStatus = HsrStatus.CANDIDATE;
                }
            }
        }

        parseTddConfiguration(scope, out);
        if (out.tddSlotPattern == null) {
            boolean hasDlConfig = scope.contains("downlinkConfigCommon") || scope.contains("frequencyInfoDL");
            boolean hasUlConfig = scope.contains("uplinkConfigCommon") || scope.contains("initialUplinkBWP");
            if (hasDlConfig && hasUlConfig && !scope.contains("tdd-UL-DL-ConfigurationCommon")) {
                out.explicitFdd = true;
            }
        }

        Integer beams = parseSsbBeamCount(scope);
        if (beams != null) out.ssbBeamCount = beams;

        if (P_FREQ_7P5.matcher(scope).find()) {
            out.nrFreqShift7p5 = true;
        }
        checkLteCrs(scope, out);
    }

    private static String appendHsrDetail(String existing, String token) {
        if (token == null || token.isEmpty()) return existing;
        if (existing == null || existing.isEmpty()) return token;
        if (existing.contains(token)) return existing;
        return existing + "; " + token;
    }

    private static void parseRedCap(String body, ParsedSignaling out) {
        String r1 = extractGroup(P_REDCAP_1RX, body);
        String r2 = extractGroup(P_REDCAP_2RX, body);
        String single = extractGroup(P_REDCAP_SINGLE, body);
        boolean hasConfig = P_REDCAP_COMMON.matcher(body).find();

        String status = null;
        if (r1 == null && r2 == null && single == null) {
            if (hasConfig) status = "支持";
        } else {
            boolean r1Barred = "barred".equalsIgnoreCase(r1);
            boolean r2Barred = "barred".equalsIgnoreCase(r2);
            boolean r1NotBarred = "notBarred".equalsIgnoreCase(r1);
            boolean r2NotBarred = "notBarred".equalsIgnoreCase(r2);

            if (r1 != null && r2 != null) {
                if (r1NotBarred && r2NotBarred) status = "支持";
                else if (r1Barred && r2NotBarred) status = "仅2Rx";
                else if (r1NotBarred && r2Barred) status = "仅1Rx";
                else if (r1Barred && r2Barred) status = "禁止";
            } else if (single != null && r1 == null && r2 == null) {
                status = "barred".equalsIgnoreCase(single) ? "禁止" : "支持";
            } else if (r1Barred || r2Barred) {
                if (r1NotBarred) status = "仅1Rx";
                else if (r2NotBarred) status = "仅2Rx";
                else status = "禁止";
            } else {
                status = "支持";
            }
        }
        out.redCapStatus = status;
        if (status != null || hasConfig || r1 != null || r2 != null || single != null) {
            out.redCapInfo = new RedCapInfo(hasConfig || status != null, r1, r2, single, status);
        }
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
        String explanation = "摘要配比按全下行/全上行时隙估算，特殊时隙内灵活符号不作为已调度上下行方向。";
        if (scsKhz > 0) {
            out.tddInfo = new TddInfo(scsKhz, out.tddSlotPattern,
                    "SCS " + scsKhz + "kHz · " + out.tddSlotDetail, explanation);
        } else {
            out.tddInfo = new TddInfo(-1, out.tddSlotPattern, out.tddSlotDetail, explanation);
        }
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
        if ("未知".equals(out.msgTypeLabel)) out.msgTypeLabel = "UECapabilityEnquiry";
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
    // 4 & 5. NR RRC Setup / Resume / Reconfiguration (Scoped CG / BWP / SCell)
    // -----------------------------------------------------------------------

    private static void parseNrRrcReconfig(String body, ParsedSignaling out) {
        if (P_SCG_RELEASE.matcher(body).find()) {
            out.scgReleased = true;
        }

        String dedScope = stripNamedBlocks(body, "sCellToAddModList", "sCellToReleaseList");
        String dedicatedSib1 = extractNamedBlock(dedScope, "dedicatedSIB1-Delivery");
        if (dedicatedSib1 != null) {
            out.isNrSib1 = true;
            out.sib1Plmns.addAll(extractSib1Plmns(dedicatedSib1));
            extractSib1CellId(dedicatedSib1, out);
            if (out.tddSlotPattern == null) {
                parseNrSib1(dedicatedSib1, out);
            }
        }

        parseNrDedicatedContainer(body, out, false, true);
    }

    private static void parseNrDedicatedContainer(String body, ParsedSignaling out,
                                                  boolean isDirectRrcSetup, boolean isReconfig) {
        List<String> mcgBlocks = extractAllNamedBlocks(body, "masterCellGroup");
        List<String> scgBlocks = extractAllNamedBlocks(body, "secondaryCellGroup");

        if (mcgBlocks.isEmpty() && scgBlocks.isEmpty()) {
            parseCellGroupContent(body, CellGroupType.MCG, out, isDirectRrcSetup, isReconfig);
            return;
        }

        for (String mcg : mcgBlocks) {
            parseCellGroupContent(mcg, CellGroupType.MCG, out, isDirectRrcSetup, isReconfig);
        }
        for (String scg : scgBlocks) {
            parseCellGroupContent(scg, CellGroupType.SCG, out, false, isReconfig);
        }

        // Handle top-level compact fragments outside masterCellGroup/secondaryCellGroup (e.g. csi-MeasConfig)
        String remainder = stripNamedBlocks(body, "masterCellGroup", "secondaryCellGroup");
        if (containsDedicatedOrCsiKeywords(remainder)) {
            parseCellGroupContent(remainder, CellGroupType.MCG, out, false, isReconfig);
        }
    }

    private static boolean containsDedicatedOrCsiKeywords(String text) {
        if (text == null || text.isEmpty()) return false;
        return containsIgnoreCase(text, "csi-ReportConfigToAddModList")
                || containsIgnoreCase(text, "nzp-CSI-RS-ResourceToAddModList")
                || containsIgnoreCase(text, "nzp-CSI-RS-ResourceToReleaseList")
                || containsIgnoreCase(text, "spCellConfig")
                || containsIgnoreCase(text, "sCellToAddModList")
                || containsIgnoreCase(text, "sCellToReleaseList")
                || containsIgnoreCase(text, "betaOffsets")
                || containsIgnoreCase(text, "pdcch-DMRS-ScramblingID");
    }

    private static void parseCellGroupContent(String cgBlock, CellGroupType group, ParsedSignaling out,
                                              boolean isDirectRrcSetup, boolean isReconfig) {
        if (cgBlock == null || cgBlock.isEmpty()) return;

        // 1. Parse SCells within this CellGroup first, then strip so they never pollute SpCell
        for (String scellList : extractAllNamedBlocks(cgBlock, "sCellToAddModList")) {
            parseSCellAddModList(scellList, group, out);
        }
        for (String relList : extractAllNamedBlocks(cgBlock, "sCellToReleaseList")) {
            parseSCellReleaseList(relList, group, out);
        }

        String spScope = stripNamedBlocks(cgBlock, "sCellToAddModList", "sCellToReleaseList");

        // 2. Direct RRCSetup rlf-TimersAndConstants (strictly NOT RRCResume / RRCReconfiguration)
        if (isDirectRrcSetup && !out.isNrRrcResume && !isReconfig && group == CellGroupType.MCG) {
            if (P_RLF_TIMERS_ACTIVE.matcher(spScope).find()) {
                out.rrcSetupHasDirectRlfTimers = true;
            }
        }

        // 3. Target SpCell common config (HO / SCG addition/change) + SCG spCellConfig servCellIndex
        String spCellCommon = extractNamedBlock(spScope, "spCellConfigCommon");
        if (spCellCommon != null) {
            Integer tPci = extractInt(P_ASN_PHYS_CELL_ID, spCellCommon);
            if (tPci != null && BandUtils.isValidNrPci(tPci)) out.targetNrPci = tPci;
            Integer tArfcn = extractInt(P_ASN_ABS_FREQ_SSB, spCellCommon);
            if (tArfcn != null && BandUtils.isValidNrArfcn(tArfcn)) out.targetNrArfcn = tArfcn;
            parseNrCommonCellConfig(spCellCommon, out);
        }

        if (group == CellGroupType.SCG) {
            for (String spCell : extractAllNamedBlocks(spScope, "spCellConfig")) {
                String spHeaderOnly = stripNamedBlocks(spCell, "spCellConfigCommon", "spCellConfigDedicated", "reconfigurationWithSync");
                Integer idx = extractInt(P_SERV_CELL_INDEX, spHeaderOnly);
                if (idx != null) {
                    out.scgSpCellServCellIndex = idx;
                }
            }
        }

        // 4. Primary CRS rate matching setup vs explicit release
        checkLteCrs(spScope, out);

        // 5. hoppingId candidate (SpCell scope only)
        Integer hop = extractInt(P_HOPPING_ID, spScope);
        if (hop != null && BandUtils.isValidNrPci(hop)) {
            out.hoppingIdCandidate = hop;
        }

        // 6. MAC config slices (same mac-CellGroupConfig container)
        for (String macBlock : extractAllNamedBlocks(spScope, "mac-CellGroupConfig")) {
            MacConfigSlice slice = new MacConfigSlice();
            slice.group = group;
            slice.srProhibitTimer = extractGroup(P_MAC_SR_PROHIBIT, macBlock);
            slice.retxBsrTimer = extractGroup(P_MAC_RETX_BSR, macBlock);
            slice.phrPeriodicTimer = extractGroup(P_MAC_PHR_PER, macBlock);
            slice.phrProhibitTimer = extractGroup(P_MAC_PHR_PROH, macBlock);
            slice.phrTxPowerFactorChange = extractGroup(P_MAC_PHR_PWR, macBlock);
            slice.phrModeOtherCg = extractGroup(P_MAC_PHR_MODE, macBlock);
            slice.sourceMsgType = out.msgTypeLabel;
            slice.sourceDirection = out.direction;
            out.macConfigs.add(slice);
        }

        // 7. Scoped Uplink BWPs: initialUplinkBWP + each uplinkBWP-ToAddModList item
        for (String initUl : extractAllNamedBlocks(spScope, "initialUplinkBWP")) {
            parseUplinkBwpBlock(initUl, group, 0, true, out);
        }
        int syntheticUlIdx = 1;
        for (String ulList : extractAllNamedBlocks(spScope, "uplinkBWP-ToAddModList")) {
            for (String item : splitListItems(ulList)) {
                Integer bwpId = extractInt(P_BWP_ID, item);
                int id = bwpId != null ? bwpId : (100 + syntheticUlIdx);
                syntheticUlIdx++;
                parseUplinkBwpBlock(item, group, id, false, out);
            }
        }
        String ulRemainder = stripNamedBlocks(spScope, "initialUplinkBWP", "uplinkBWP-ToAddModList",
                "initialDownlinkBWP", "downlinkBWP-ToAddModList");
        if (containsUplinkDedicatedFields(ulRemainder)) {
            parseUplinkBwpBlock(ulRemainder, group, 0, true, out);
        }

        // 8. Scoped Downlink BWPs: initialDownlinkBWP + each downlinkBWP-ToAddModList item
        for (String initDl : extractAllNamedBlocks(spScope, "initialDownlinkBWP")) {
            parseDownlinkBwpBlock(initDl, group, 0, true, out);
        }
        int syntheticDlIdx = 1;
        for (String dlList : extractAllNamedBlocks(spScope, "downlinkBWP-ToAddModList")) {
            for (String item : splitListItems(dlList)) {
                Integer bwpId = extractInt(P_BWP_ID, item);
                int id = bwpId != null ? bwpId : (100 + syntheticDlIdx);
                syntheticDlIdx++;
                parseDownlinkBwpBlock(item, group, id, false, out);
            }
        }
        if (containsDownlinkDedicatedFields(ulRemainder)) {
            parseDownlinkBwpBlock(ulRemainder, group, 0, true, out);
        }

        // 9. NZP-CSI-RS (add/mod + explicit release) & CSI Report Config (SpCell csi-MeasConfig)
        parseNzpCsiRs(spScope, group, out);
        for (String csiBlock : extractAllNamedBlocks(spScope, "csi-ReportConfigToAddModList")) {
            for (String item : splitListItems(csiBlock)) {
                if (P_CSI_APERIODIC.matcher(item).find() && P_CSI_TIME_RESTR_OFF.matcher(item).find()) {
                    out.hasCsiAperiodicNoTimeRestr = true;
                }
                if (P_CSI_NON_APERIODIC.matcher(item).find()) {
                    out.hasCsiNonAperiodic = true;
                }
            }
        }

        // 10. Tightened missing PUCCH power control check ONLY on complete RRCSetup with explicit active pucch-Config
        if (isDirectRrcSetup && group == CellGroupType.MCG) {
            boolean hasExplicitPucchCfg = false;
            boolean hasAnyPucchPowerCtrlOrDeltaF = false;
            for (BwpPucchConfig cfg : out.bwpPucchConfigs) {
                if (cfg.hasPucchConfig) hasExplicitPucchCfg = true;
                if (cfg.hasPucchPowerControl || cfg.deltaF != null) hasAnyPucchPowerCtrlOrDeltaF = true;
            }
            if (hasExplicitPucchCfg && !hasAnyPucchPowerCtrlOrDeltaF) {
                out.rrcSetupMissingPucchPowerControl = true;
            }
        }
    }

    private static boolean containsUplinkDedicatedFields(String s) {
        return containsIgnoreCase(s, "pucch-PowerControl")
                || containsIgnoreCase(s, "pucch-Config")
                || containsIgnoreCase(s, "pusch-PowerControl")
                || containsIgnoreCase(s, "pusch-Config")
                || containsIgnoreCase(s, "betaOffsets")
                || containsIgnoreCase(s, "resourceSetToAddModList")
                || containsIgnoreCase(s, "schedulingRequestResourceToAddModList")
                || containsIgnoreCase(s, "srs-ResourceToAddModList")
                || containsIgnoreCase(s, "deltaF-PUCCH-f");
    }

    private static boolean containsDownlinkDedicatedFields(String s) {
        return containsIgnoreCase(s, "pdcch-DMRS-ScramblingID")
                || containsIgnoreCase(s, "zp-CSI-RS-Resource")
                || containsIgnoreCase(s, "pdsch-Config")
                || containsIgnoreCase(s, "dmrs-Downlink");
    }

    private static void parseUplinkBwpBlock(String ulBlock, CellGroupType group, int bwpId,
                                            boolean initialBwp, ParsedSignaling out) {
        if (ulBlock == null || ulBlock.isEmpty()) return;

        // PUCCH config for this BWP
        boolean hasPucchCfg = P_PUCCH_CFG_ACTIVE.matcher(ulBlock).find();
        boolean hasPucchPc = P_PUCCH_PC_ACTIVE.matcher(ulBlock).find();
        Integer[] deltaF = extractNrPucchDeltaFArray(ulBlock);

        BwpPucchConfig pucch = new BwpPucchConfig();
        pucch.group = group;
        pucch.bwpId = bwpId;
        pucch.initialBwp = initialBwp;
        pucch.hasPucchConfig = hasPucchCfg;
        pucch.hasPucchPowerControl = hasPucchPc || deltaF != null;
        pucch.deltaF = deltaF;
        pucch.sourceMsgType = out.msgTypeLabel;
        pucch.sourceDirection = out.direction;

        for (String srBlock : extractAllNamedBlocks(ulBlock, "schedulingRequestResourceToAddModList")) {
            Matcher srm = P_SR_RESOURCE.matcher(srBlock);
            while (srm.find()) {
                try {
                    pucch.srResources.add(Integer.parseInt(srm.group(1)));
                } catch (NumberFormatException ignored) {
                }
            }
        }

        for (String resSetsBlock : extractAllNamedBlocks(ulBlock, "resourceSetToAddModList")) {
            Matcher setM = P_PUCCH_SET_ID.matcher(resSetsBlock);
            int prevEnd = -1;
            int prevId = -1;
            while (setM.find()) {
                if (prevId >= 0) {
                    Set<Integer> ids = extractPucchResourceListIds(resSetsBlock.substring(prevEnd, setM.start()));
                    if (ids != null) pucch.resourceSets.put(prevId, ids);
                }
                try {
                    prevId = Integer.parseInt(setM.group(1));
                } catch (NumberFormatException e) {
                    prevId = -1;
                }
                prevEnd = setM.end();
            }
            if (prevId >= 0) {
                Set<Integer> ids = extractPucchResourceListIds(resSetsBlock.substring(prevEnd));
                if (ids != null) pucch.resourceSets.put(prevId, ids);
            }
        }

        if (pucch.hasPucchConfig || pucch.hasPucchPowerControl || pucch.deltaF != null
                || !pucch.resourceSets.isEmpty() || !pucch.srResources.isEmpty()) {
            out.bwpPucchConfigs.add(pucch);
        }

        // PUSCH config for this BWP (alpha, tpc-Accumulation, BetaOffsets)
        BwpPuschConfig pusch = new BwpPuschConfig();
        pusch.group = group;
        pusch.bwpId = bwpId;
        pusch.initialBwp = initialBwp;
        pusch.sourceMsgType = out.msgTypeLabel;
        pusch.sourceDirection = out.direction;

        List<String> alphaScopes = extractAllNamedBlocks(ulBlock, "p0-AlphaSets");
        if (alphaScopes.isEmpty()) {
            alphaScopes = extractAllNamedBlocks(ulBlock, "pusch-PowerControl");
        }
        if (alphaScopes.isEmpty() && containsIgnoreCase(ulBlock, "alpha")) {
            alphaScopes = Collections.singletonList(ulBlock);
        }
        for (String alphaScope : alphaScopes) {
            Matcher am = P_ALPHA_VAL.matcher(alphaScope);
            while (am.find()) {
                pusch.alphas.add(am.group(1).toLowerCase(Locale.ROOT));
            }
        }
        if (P_TPC_DISABLED.matcher(ulBlock).find()) {
            pusch.tpcAccumulationDisabled = Boolean.TRUE;
        }

        List<String> betaBlocks = extractAllNamedBlocks(ulBlock, "betaOffsets");
        if (betaBlocks.isEmpty() && containsIgnoreCase(ulBlock, "betaOffsetACK-Index1")) {
            betaBlocks = Collections.singletonList(ulBlock);
        }
        String bwpLabel = pusch.scopeLabel();
        for (String betaBlock : betaBlocks) {
            String sourceKind = containsIgnoreCase(betaBlock, "dynamic") ? "dynamic" : "semiStatic";
            List<String> groupItems = splitListItems(betaBlock);
            for (String item : groupItems) {
                // Also split if multiple betaOffsetACK-Index1 appear consecutively inside one item
                Matcher bm = P_BETA_ACK1.matcher(item);
                List<Integer> starts = new ArrayList<>();
                while (bm.find()) starts.add(bm.start());
                if (starts.isEmpty()) {
                    BetaOffsetGroup g = parseBetaGroupSpan(item, sourceKind, bwpLabel, out.msgTypeLabel, out.direction);
                    if (g != null) pusch.betaGroups.add(g);
                } else {
                    for (int k = 0; k < starts.size(); k++) {
                        int s = starts.get(k);
                        int e = (k + 1 < starts.size()) ? starts.get(k + 1) : item.length();
                        BetaOffsetGroup g = parseBetaGroupSpan(item.substring(s, e), sourceKind, bwpLabel, out.msgTypeLabel, out.direction);
                        if (g != null) pusch.betaGroups.add(g);
                    }
                }
            }
        }

        // Track UL 1024QAM inside pusch-Config strictly separate from pdsch-Config
        for (String puschBlock : extractAllNamedBlocks(ulBlock, "pusch-Config")) {
            String withoutPdsch = stripNamedBlocks(puschBlock, "pdsch-Config");
            if (P_MCS_1024.matcher(withoutPdsch).find()) {
                pusch.ul1024Qam = true;
            }
        }

        if (!pusch.alphas.isEmpty() || pusch.tpcAccumulationDisabled != null
                || !pusch.betaGroups.isEmpty() || pusch.ul1024Qam) {
            out.bwpPuschConfigs.add(pusch);
        }

        // SRS resources in this BWP
        for (String srsBlock : extractAllNamedBlocks(ulBlock, "srs-ResourceToAddModList")) {
            for (String item : splitListItems(srsBlock)) {
                Matcher rm = P_SRS_RES_ID.matcher(item);
                List<Integer> starts = new ArrayList<>();
                while (rm.find()) starts.add(rm.start());
                if (starts.isEmpty()) {
                    boolean comb2 = P_SRS_COMB2.matcher(item).find();
                    boolean start4 = P_SRS_START4.matcher(item).find();
                    boolean seq0 = P_SRS_SEQ0.matcher(item).find();
                    if (comb2 || start4 || seq0) {
                        out.srsResources.add(new SrsResourceEntry(group, bwpId, 0, comb2, start4, seq0));
                    }
                } else {
                    for (int k = 0; k < starts.size(); k++) {
                        int s = starts.get(k);
                        int e = (k + 1 < starts.size()) ? starts.get(k + 1) : item.length();
                        String span = item.substring(s, e);
                        Integer resId = extractInt(P_SRS_RES_ID, span);
                        out.srsResources.add(new SrsResourceEntry(group, bwpId,
                                resId != null ? resId : k,
                                P_SRS_COMB2.matcher(span).find(),
                                P_SRS_START4.matcher(span).find(),
                                P_SRS_SEQ0.matcher(span).find()));
                    }
                }
            }
        }
    }

    private static BetaOffsetGroup parseBetaGroupSpan(String span, String sourceKind, String bwpScope,
                                                      String msgType, Direction direction) {
        BetaOffsetGroup g = new BetaOffsetGroup(sourceKind, bwpScope, msgType, direction);
        g.values[0] = extractInt(P_BETA_ACK1, span);
        g.values[1] = extractInt(P_BETA_ACK2, span);
        g.values[2] = extractInt(P_BETA_ACK3, span);
        g.values[3] = extractInt(P_BETA_CSI1_1, span);
        g.values[4] = extractInt(P_BETA_CSI1_2, span);
        g.values[5] = extractInt(P_BETA_CSI2_1, span);
        g.values[6] = extractInt(P_BETA_CSI2_2, span);
        for (Integer v : g.values) {
            if (v != null) return g;
        }
        return null;
    }

    private static void parseDownlinkBwpBlock(String dlBlock, CellGroupType group, int bwpId,
                                              boolean initialBwp, ParsedSignaling out) {
        if (dlBlock == null || dlBlock.isEmpty()) return;

        BwpPdschConfig pdsch = new BwpPdschConfig();
        pdsch.group = group;
        pdsch.bwpId = bwpId;
        pdsch.initialBwp = initialBwp;
        pdsch.sourceMsgType = out.msgTypeLabel;
        pdsch.sourceDirection = out.direction;

        // PDCCH DMRS scrambling IDs
        Matcher scramM = P_PDCCH_SCRAMBLING.matcher(dlBlock);
        while (scramM.find()) {
            try {
                int id = Integer.parseInt(scramM.group(1));
                if (id >= 0 && id <= 65535) {
                    pdsch.pdcchScramblingIds.add(id);
                }
            } catch (NumberFormatException ignored) {
            }
        }

        // ZP-CSI-RS add/mod and release
        for (String zpBlock : extractAllNamedBlocks(dlBlock, "zp-CSI-RS-ResourceToAddModList")) {
            Matcher zpM = P_ZP_CSI_RS_ID.matcher(zpBlock);
            while (zpM.find()) {
                try {
                    pdsch.zpCsiRsAddIds.add(Integer.parseInt(zpM.group(1)));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        for (String relBlock : extractAllNamedBlocks(dlBlock, "zp-CSI-RS-ResourceToReleaseList")) {
            Matcher m = P_INT_TOKEN.matcher(stripReleaseListHeader(relBlock, "zp-CSI-RS-ResourceToReleaseList"));
            while (m.find()) {
                try {
                    pdsch.zpCsiRsReleaseIds.add(Integer.parseInt(m.group(1)));
                } catch (NumberFormatException ignored) {
                }
            }
        }

        // Same-DMRS-block type2 + maxLength=len2 check (never mix MappingTypeA and MappingTypeB!)
        List<String> dmrsBlocks = new ArrayList<>();
        dmrsBlocks.addAll(extractAllNamedBlocks(dlBlock, "dmrs-DownlinkForPDSCH-MappingTypeA"));
        dmrsBlocks.addAll(extractAllNamedBlocks(dlBlock, "dmrs-DownlinkForPDSCH-MappingTypeB"));
        for (String db : dmrsBlocks) {
            if (P_DMRS_TYPE2.matcher(db).find() && P_DMRS_LEN2.matcher(db).find()) {
                pdsch.hasDmrsType2Len2 = true;
            }
        }
        if (dmrsBlocks.isEmpty()) {
            for (String pb : extractAllNamedBlocks(dlBlock, "pdsch-Config")) {
                String clean = stripNamedBlocks(pb, "pusch-Config");
                if (P_DMRS_TYPE2.matcher(clean).find() && P_DMRS_LEN2.matcher(clean).find()) {
                    pdsch.hasDmrsType2Len2 = true;
                }
            }
        }

        // DL 1024QAM strictly inside pdsch-Config
        if (hasDl1024QamInPdsch(dlBlock)) {
            pdsch.dl1024Qam = true;
        }

        if (!pdsch.pdcchScramblingIds.isEmpty() || !pdsch.zpCsiRsAddIds.isEmpty()
                || !pdsch.zpCsiRsReleaseIds.isEmpty() || pdsch.hasDmrsType2Len2 || pdsch.dl1024Qam) {
            out.bwpPdschConfigs.add(pdsch);
        }
    }

    private static boolean hasDl1024QamInPdsch(String scope) {
        if (!containsIgnoreCase(scope, "pdsch-Config") || !containsIgnoreCase(scope, "qam1024")) {
            return false;
        }
        String[] lines = scope.split("\\r?\\n");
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
                return true;
            }

            braceDepth += openBraces - closeBraces;
            if (inPdschConfig && pdschUsedBraces && braceDepth <= pdschEntryBraceDepth && closeBraces > 0) {
                inPdschConfig = false;
                pdschUsedBraces = false;
            }
        }
        return false;
    }

    private static void parseNzpCsiRs(String spScope, CellGroupType group, ParsedSignaling out) {
        for (String nzpBlock : extractAllNamedBlocks(spScope, "nzp-CSI-RS-ResourceToAddModList")) {
            for (String item : splitListItems(nzpBlock)) {
                Matcher idM = P_NZP_CSI_RS_ID.matcher(item);
                List<Integer> starts = new ArrayList<>();
                while (idM.find()) starts.add(idM.start());
                if (starts.isEmpty()) continue;
                for (int k = 0; k < starts.size(); k++) {
                    int s = starts.get(k);
                    int e = (k + 1 < starts.size()) ? starts.get(k + 1) : item.length();
                    String span = item.substring(s, e);
                    Integer id = extractInt(P_NZP_CSI_RS_ID, span);
                    Integer scram = extractInt(P_NZP_SCRAMBLING_ID, span);
                    if (id != null) {
                        out.nzpCsiRsEntries.add(new NzpCsiRsEntry(group, id, scram, false));
                    }
                }
            }
        }
        for (String relBlock : extractAllNamedBlocks(spScope, "nzp-CSI-RS-ResourceToReleaseList")) {
            Matcher m = P_INT_TOKEN.matcher(stripReleaseListHeader(relBlock, "nzp-CSI-RS-ResourceToReleaseList"));
            while (m.find()) {
                try {
                    out.nzpCsiRsEntries.add(new NzpCsiRsEntry(group, Integer.parseInt(m.group(1)), null, true));
                } catch (NumberFormatException ignored) {
                }
            }
        }
    }

    private static void parseSCellAddModList(String scellListBlock, CellGroupType group, ParsedSignaling out) {
        for (String item : splitListItems(scellListBlock)) {
            Integer idx = extractInt(P_SCELL_INDEX, item);
            if (idx == null) continue;
            SCellDelta delta = new SCellDelta();
            delta.group = group;
            delta.sCellIndex = idx;
            delta.release = false;
            delta.sourceMsgType = out.msgTypeLabel;

            String common = extractNamedBlock(item, "sCellConfigCommon");
            if (common != null) {
                Integer pci = extractInt(P_ASN_PHYS_CELL_ID, common);
                if (pci != null && BandUtils.isValidNrPci(pci)) delta.physCellId = pci;
                Integer arfcn = extractInt(P_ASN_ABS_FREQ_SSB, common);
                if (arfcn != null && BandUtils.isValidNrArfcn(arfcn)) delta.ssbArfcn = arfcn;
                ParsedSignaling tmp = new ParsedSignaling();
                parseTddConfiguration(common, tmp);
                delta.tddSlotPattern = tmp.tddSlotPattern;
            }
            if (P_LTE_CRS_RELEASE.matcher(item).find()) {
                delta.lteCrsSetup = Boolean.FALSE;
            } else if (P_LTE_CRS_SETUP.matcher(item).find()) {
                delta.lteCrsSetup = Boolean.TRUE;
            }
            Matcher scramM = P_PDCCH_SCRAMBLING.matcher(item);
            while (scramM.find()) {
                try {
                    int id = Integer.parseInt(scramM.group(1));
                    if (id >= 0 && id <= 65535) delta.pdcchScramblingIds.add(id);
                } catch (NumberFormatException ignored) {
                }
            }
            if (hasDl1024QamInPdsch(item)) {
                delta.dl1024Qam = true;
            }
            Matcher am = P_ALPHA_VAL.matcher(item);
            while (am.find()) {
                String a = am.group(1).toLowerCase(Locale.ROOT);
                if ("alpha1".equals(a)) delta.hasPuschAlpha1 = true;
                else if ("alpha07".equals(a)) delta.hasPuschAlpha07 = true;
            }
            out.scellDeltas.add(delta);
        }
    }

    private static void parseSCellReleaseList(String relListBlock, CellGroupType group, ParsedSignaling out) {
        String cleaned = stripReleaseListHeader(relListBlock, "sCellToReleaseList");
        Matcher m = P_INT_TOKEN.matcher(cleaned);
        while (m.find()) {
            try {
                SCellDelta delta = new SCellDelta();
                delta.group = group;
                delta.sCellIndex = Integer.parseInt(m.group(1));
                delta.release = true;
                delta.sourceMsgType = out.msgTypeLabel;
                out.scellDeltas.add(delta);
            } catch (NumberFormatException ignored) {
            }
        }
    }

    private static String stripReleaseListHeader(String block, String listName) {
        String s = block.replaceFirst("(?i)^[^\\r\\n]*\\b" + Pattern.quote(listName) + "\\b[^\\r\\n]*(?:\\r?\\n|$)", "");
        return s.replaceAll("(?im)^\\s*(?:\\[\\d+\\]\\s*[:=]\\s*|SCellIndex\\s*[:=]\\s*|NZP-CSI-RS-ResourceId\\s*[:=]\\s*|ZP-CSI-RS-ResourceId\\s*[:=]\\s*)", "");
    }

    private static Integer[] extractNrPucchDeltaFArray(String scope) {
        Integer[] vals = new Integer[5];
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
        return any ? vals : null;
    }

    /**
     * Synchronizes legacy summary fields on ParsedSignaling from scoped BWP/CellGroup structures
     * without loosening BWP isolation.
     */
    private static void syncLegacyAggregates(ParsedSignaling out) {
        for (BwpPucchConfig cfg : out.bwpPucchConfigs) {
            if (cfg.deltaF != null) {
                if (out.nrPucchDeltaF == null) out.nrPucchDeltaF = new Integer[5];
                for (int i = 0; i < 5; i++) {
                    if (cfg.deltaF[i] != null && out.nrPucchDeltaF[i] == null) {
                        out.nrPucchDeltaF[i] = cfg.deltaF[i];
                    }
                }
                out.hasAnyNrPucchDeltaF = true;
            }
            if (cfg.srResources.contains(31)) out.hasEricssonSr31 = true;
            boolean hasSet0 = isExactRangeSet(cfg.resourceSets.get(0), 0, 7);
            boolean hasSet1 = isExactRangeSet(cfg.resourceSets.get(1), 8, 9);
            if (hasSet0) out.hasEricssonPucchSet0 = true;
            if (hasSet1) out.hasEricssonPucchSet1 = true;
            if (hasSet0 && hasSet1) out.hasEricssonPucchSets = true;
        }

        boolean sawAlpha1 = false;
        boolean sawPartial = false;
        for (BwpPuschConfig cfg : out.bwpPuschConfigs) {
            for (String a : cfg.alphas) {
                if ("alpha1".equals(a)) sawAlpha1 = true;
                else sawPartial = true;
            }
            for (BetaOffsetGroup bg : cfg.betaGroups) {
                Integer[] v = bg.values;
                boolean ericssonForm1 = eqInt(v[0], 8) && eqInt(v[3], 10) && eqInt(v[5], 7);
                boolean ericssonForm2 = eqInt(v[0], 8) && eqInt(v[1], 10) && eqInt(v[2], 7);
                if (ericssonForm1 || ericssonForm2) {
                    out.hasEricssonBetaOffsets = true;
                }
            }
        }
        if (sawAlpha1 && !sawPartial) out.hasPuschAlpha1 = true;
        else if (sawPartial) out.hasPuschPartialAlpha = true;

        for (BwpPdschConfig cfg : out.bwpPdschConfigs) {
            out.pdcchDmrsScramblingIds.addAll(cfg.pdcchScramblingIds);
            out.zpCsiRsIds.addAll(cfg.zpCsiRsAddIds);
            if (cfg.dl1024Qam) out.dl1024Qam = true;
            if (isEricssonZpCsiRsSet(cfg.zpCsiRsAddIds)) {
                out.hasEricssonZpCsiRs = true;
            }
        }

        for (SrsResourceEntry srs : out.srsResources) {
            if (srs.comb2 && srs.startPosition4 && srs.sequenceId0) {
                out.hasEricssonSrs = true;
            }
        }

        for (MacConfigSlice mac : out.macConfigs) {
            int mask = 0;
            if ("ms16".equalsIgnoreCase(mac.srProhibitTimer)) mask |= MAC_BIT_SR_PROHIBIT_16;
            if ("sf1280".equalsIgnoreCase(mac.retxBsrTimer)) mask |= MAC_BIT_RETX_BSR_1280;
            if ("sf100".equalsIgnoreCase(mac.phrPeriodicTimer)) mask |= MAC_BIT_PHR_PER_100;
            if ("sf50".equalsIgnoreCase(mac.phrProhibitTimer)) mask |= MAC_BIT_PHR_PROH_50;
            if ("dB3".equalsIgnoreCase(mac.phrTxPowerFactorChange)) mask |= MAC_BIT_PHR_PWR_DB3;
            if ("real".equalsIgnoreCase(mac.phrModeOtherCg)) mask |= MAC_BIT_PHR_MODE_REAL;
            out.ericssonMacMask |= mask;
            if (isEricssonMacMask(mask)) out.hasEricssonMac = true;
        }

        if (out.hasCsiAperiodicNoTimeRestr && !out.hasCsiNonAperiodic) {
            out.hasEricssonAperiodicCsi = true;
        }
    }

    private static boolean eqInt(Integer v, int target) {
        return v != null && v == target;
    }

    private static Set<Integer> extractPucchResourceListIds(String chunk) {
        String resList = extractNamedBlock(chunk, "resourceList");
        if (resList == null) return null;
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

    static boolean isExactRangeSet(Set<Integer> ids, int min, int max) {
        if (ids == null || ids.size() != (max - min + 1)) return false;
        for (int i = min; i <= max; i++) {
            if (!ids.contains(i)) return false;
        }
        return true;
    }

    // -----------------------------------------------------------------------
    // Helpers: SIB1 PLMNs, Cell Identity, ASN.1 Block Scoping, List Splitting
    // -----------------------------------------------------------------------

    private static final Pattern P_MCC_HEADER = Pattern.compile("(?i)^(?:.*->\\s*)?mcc(?:$|\\s*[:={(\\[\\s])");
    private static final Pattern P_MNC_HEADER = Pattern.compile("(?i)^(?:.*->\\s*)?mnc(?:$|\\s*[:={(\\[\\s])");
    private static final Pattern P_DIGIT_LINE = Pattern.compile("^\\s*(?:\\[\\d+\\]\\s*[:=]\\s*|MCC-MNC-Digit\\s*[:=]\\s*)?(\\d)\\s*,?\\s*$");
    private static final Pattern P_SINGLE_DIGIT = Pattern.compile("\\b(\\d)\\b");

    static List<String> extractSib1Plmns(String body) {
        List<String> out = new ArrayList<>();
        if (body == null || body.isEmpty()) return out;
        if (!body.contains("plmn-Identity") && !body.contains("cellAccessRelatedInfo")) {
            return out;
        }

        String scope = extractNamedBlock(body, "plmn-IdentityInfoList");
        if (scope == null) scope = extractNamedBlock(body, "cellAccessRelatedInfo");
        if (scope == null) scope = extractNamedBlock(body, "plmn-IdentityList");
        if (scope == null) scope = body;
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
            String afterKey = stripMccMncPrefix(t);
            if (!afterKey.isEmpty()) {
                extractInlineDigits(afterKey, sb, 3);
            }

            int j = i + 1;
            if (sb.length() == 0) {
                boolean insideBraces = t.contains("{") && !t.contains("}");
                while (j < lines.length) {
                    String nextLine = lines[j];
                    String nextTrim = nextLine.trim();
                    if (nextTrim.isEmpty()) { j++; continue; }
                    if (nextTrim.equals("{")) { insideBraces = true; j++; continue; }
                    if (nextTrim.equals("}") || nextTrim.equals("},")) { j++; break; }
                    if (!insideBraces && leadingIndent(nextLine) <= headerIndent && !nextTrim.startsWith("[")) {
                        break;
                    }
                    Matcher dm = P_DIGIT_LINE.matcher(nextTrim);
                    if (dm.matches()) {
                        sb.append(dm.group(1));
                        j++;
                        continue;
                    }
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
                if (sb.length() == 3) lastMcc = sb.toString();
            } else if (lastMcc != null && (sb.length() == 2 || sb.length() == 3)) {
                String plmn = lastMcc + sb;
                if (!out.contains(plmn)) out.add(plmn);
            }
            i = j - 1;
        }
        return out;
    }

    private static boolean isMccLine(String trimmed) {
        if (trimmed.equalsIgnoreCase("mcc")) return true;
        if (!P_MCC_HEADER.matcher(trimmed).find()) return false;
        return !containsIgnoreCase(trimmed, "mcc-mnc-digit");
    }

    private static boolean isMncLine(String trimmed) {
        if (trimmed.equalsIgnoreCase("mnc")) return true;
        if (!P_MNC_HEADER.matcher(trimmed).find()) return false;
        return !containsIgnoreCase(trimmed, "mcc-mnc-digit");
    }

    private static String stripMccMncPrefix(String trimmed) {
        String lower = trimmed.toLowerCase(Locale.ROOT);
        int idx = lower.lastIndexOf("mcc");
        if (idx < 0) idx = lower.lastIndexOf("mnc");
        return idx < 0 ? "" : trimmed.substring(idx + 3).trim();
    }

    private static void extractInlineDigits(String text, StringBuilder sb, int maxDigits) {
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

        int quoteB = lower.indexOf("'b");
        if (quoteB > 0) {
            int firstQuote = trimmed.indexOf('\'');
            if (firstQuote >= 0 && firstQuote < quoteB) {
                String bits = trimmed.substring(firstQuote + 1, quoteB).replaceAll("\\s+", "");
                if (!bits.isEmpty() && bits.length() <= 63 && bits.matches("[01]+")) {
                    try { return Long.parseLong(bits, 2); } catch (NumberFormatException ignored) {}
                }
            }
        }
        int quoteH = lower.indexOf("'h");
        if (quoteH > 0) {
            int firstQuote = trimmed.indexOf('\'');
            if (firstQuote >= 0 && firstQuote < quoteH) {
                String hex = trimmed.substring(firstQuote + 1, quoteH).replaceAll("\\s+", "");
                if (!hex.isEmpty() && hex.length() <= 16 && hex.matches("[0-9a-fA-F]+")) {
                    try { return Long.parseUnsignedLong(hex, 16); } catch (NumberFormatException ignored) {}
                }
            }
        }
        if (lower.startsWith("0x")) {
            String hex = lower.substring(2).split("[^0-9a-f]")[0];
            if (!hex.isEmpty() && hex.length() <= 16) {
                try { return Long.parseUnsignedLong(hex, 16); } catch (NumberFormatException ignored) {}
            }
        }
        String beforeParen = trimmed;
        int parenIdx = trimmed.indexOf('(');
        if (parenIdx > 0) beforeParen = trimmed.substring(0, parenIdx).trim();
        String compact = beforeParen.replaceAll("\\s+", "");
        if (compact.length() >= 8 && compact.length() <= 63 && compact.matches("[01]+")) {
            try { return Long.parseLong(compact, 2); } catch (NumberFormatException ignored) {}
        }
        return null;
    }

    /**
     * Splits an ASN.1 list block (e.g. uplinkBWP-ToAddModList or sCellToAddModList) into individual
     * element blocks, preserving boundaries for [0]/[1] indented lists and braced { ... } items.
     */
    static List<String> splitListItems(String listBlock) {
        List<String> items = new ArrayList<>();
        if (listBlock == null || listBlock.isEmpty()) return items;
        String[] lines = listBlock.split("\\r?\\n");
        if (lines.length <= 1) {
            items.add(listBlock);
            return items;
        }

        int listIndent = leadingIndent(lines[0]);
        int itemIndent = -1;
        List<Integer> bracketStarts = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            String t = lines[i].trim();
            if (t.matches("^\\[\\d+\\].*")) {
                int ind = leadingIndent(lines[i]);
                if (itemIndent < 0 || ind < itemIndent) {
                    itemIndent = ind;
                    bracketStarts.clear();
                    bracketStarts.add(i);
                } else if (ind == itemIndent) {
                    bracketStarts.add(i);
                }
            }
        }
        if (bracketStarts.size() >= 1 && itemIndent > listIndent) {
            for (int k = 0; k < bracketStarts.size(); k++) {
                int start = bracketStarts.get(k);
                int end = (k + 1 < bracketStarts.size()) ? bracketStarts.get(k + 1) : lines.length;
                StringBuilder sb = new StringBuilder();
                for (int r = start; r < end; r++) sb.append(lines[r]).append('\n');
                items.add(sb.toString());
            }
            return items;
        }

        // Fallback: brace-delimited items at depth 2 inside outer `{ ... }`
        if (listBlock.indexOf('{') >= 0) {
            int depth = 0;
            int itemStart = -1;
            int n = listBlock.length();
            for (int i = 0; i < n; i++) {
                char c = listBlock.charAt(i);
                if (c == '{') {
                    depth++;
                    if (depth == 2) itemStart = i;
                } else if (c == '}') {
                    if (depth == 2 && itemStart >= 0) {
                        items.add(listBlock.substring(itemStart, i + 1));
                        itemStart = -1;
                    }
                    depth = Math.max(0, depth - 1);
                }
            }
            if (!items.isEmpty()) return items;
        }

        items.add(listBlock);
        return items;
    }

    static String extractNamedBlock(String body, String fieldName) {
        List<String> all = extractAllNamedBlocks(body, fieldName);
        return all.isEmpty() ? null : all.get(0);
    }

    private static boolean matchesFieldHeader(String line, String fieldName) {
        int pos = 0;
        int nameLen = fieldName.length();
        while (pos <= line.length() - nameLen) {
            int idx = indexOfIgnoreCase(line, fieldName, pos);
            if (idx < 0) return false;
            boolean leftOk = (idx == 0) || !isFieldIdentChar(line.charAt(idx - 1));
            int end = idx + nameLen;
            boolean rightOk = (end == line.length()) || !isFieldIdentChar(line.charAt(end));
            if (leftOk && rightOk) return true;
            pos = idx + 1;
        }
        return false;
    }

    private static int indexOfIgnoreCase(String haystack, String needle, int fromIndex) {
        int max = haystack.length() - needle.length();
        for (int i = fromIndex; i <= max; i++) {
            if (haystack.regionMatches(true, i, needle, 0, needle.length())) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isFieldIdentChar(char c) {
        char lc = Character.toLowerCase(c);
        return (lc >= 'a' && lc <= 'z') || (lc >= '0' && lc <= '9') || lc == '_' || lc == '-';
    }

    private static boolean isExplicitlyEmptyFieldLine(String line, String fieldName) {
        int idx = indexOfIgnoreCase(line, fieldName, 0);
        while (idx >= 0) {
            boolean leftOk = (idx == 0) || !isFieldIdentChar(line.charAt(idx - 1));
            int end = idx + fieldName.length();
            boolean rightOk = (end == line.length()) || !isFieldIdentChar(line.charAt(end));
            if (leftOk && rightOk) {
                String tail = line.substring(end).trim().toLowerCase(Locale.ROOT);
                if (tail.startsWith("->")) tail = tail.substring(2).trim();
                else if (tail.startsWith(":") || tail.startsWith("=")) tail = tail.substring(1).trim();
                return tail.startsWith("release") || tail.startsWith("null")
                        || tail.startsWith("none") || tail.startsWith("absent");
            }
            idx = indexOfIgnoreCase(line, fieldName, idx + 1);
        }
        return false;
    }

    static List<String> extractAllNamedBlocks(String body, String fieldName) {
        List<String> blocks = new ArrayList<>();
        if (body == null || body.isEmpty() || fieldName == null || fieldName.isEmpty()) return blocks;
        if (!containsIgnoreCase(body, fieldName)) return blocks;

        String[] lines = body.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (!matchesFieldHeader(line, fieldName)) continue;
            if (isExplicitlyEmptyFieldLine(line, fieldName)) continue;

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
                    if (trimmed.startsWith("{")) usesBraces = true;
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
                if (singleLineBraced) continue;

                boolean checkedNextForAllman = false;
                int j = i + 1;
                while (j < lines.length) {
                    String next = lines[j];
                    String trimmed = next.trim();
                    if (trimmed.isEmpty()) { j++; continue; }
                    if (!usesBraces && !checkedNextForAllman) {
                        checkedNextForAllman = true;
                        if (trimmed.startsWith("{")) usesBraces = true;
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
        return indexOfIgnoreCase(haystack, needle, 0) >= 0;
    }

    private static String extractPacketPlmn(String body) {
        int mccIdx = body.indexOf("mcc");
        if (mccIdx < 0) return null;
        String sub = body.substring(mccIdx, Math.min(body.length(), mccIdx + 400));
        String[] lines = sub.split("\\r?\\n");

        StringBuilder mcc = new StringBuilder();
        StringBuilder mnc = new StringBuilder();
        int mode = 0;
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
            out.direction = src.direction;
            out.msgTypeLabel = src.msgTypeLabel;
            out.isNrPacket = src.isNrPacket;
            out.isLtePacket = src.isLtePacket;
            out.rawPacketPci = src.rawPacketPci;
            out.packetPciInvalid = src.packetPciInvalid;
            out.rawPacketFrequency = src.rawPacketFrequency;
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
