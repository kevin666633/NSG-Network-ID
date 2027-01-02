package com.nsgmod.networkid;

import com.nsgmod.networkid.BandUtils.FreqRange;
import com.nsgmod.networkid.SignalingModels.CellRole;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Maintainable, versioned local rule definitions, weights (in half-points: 2 = 1.0 pt),
 * evidence group caps, and confirmation thresholds.
 *
 * <p>Adjust weights, caps, or confirmation thresholds centrally in this class; all scoring,
 * compact banners, details, history, and sample exports derive from the same registry.
 */
public final class VendorRules {

    public static final String RULE_VERSION = "1.3.0-r1";

    // Vendor display order used for tie-breaking readability (e.g. 华为/大唐).
    public static final String[] VENDOR_ORDER = {
            "华为", "大唐", "中兴", "爱立信", "诺基亚", "三星"
    };

    // Evidence group identifiers
    public static final String GRP_SIB1       = "SIB1";
    public static final String GRP_UE_CAP     = "UE_CAP";
    public static final String GRP_PUCCH      = "PUCCH";
    public static final String GRP_PUSCH      = "PUSCH";
    public static final String GRP_PDSCH      = "PDSCH_PDCCH";
    public static final String GRP_MAC_RRC    = "MAC_RRC";
    public static final String GRP_CSI_SRS    = "CSI_SRS";
    public static final String GRP_SCELL_AUX  = "SCELL_AUX";

    // Confirmation thresholds (in half-points: 10 = 5.0 pts, 6 = 3.0 pts)
    public static final int CONFIRM_MIN_HALF_POINTS = 10;
    public static final int CONFIRM_MIN_LEAD_HALF_POINTS = 6;
    public static final int CONFLICT_MAX_GAP_HALF_POINTS = 2; // < 1.0 pt gap when both >= 2.0 pts
    public static final int CONFLICT_MIN_SCORE_HALF_POINTS = 4; // >= 2.0 pts to show joint conflict

    public static final Map<String, Integer> GROUP_CAPS_HALF_POINTS;

    static {
        Map<String, Integer> caps = new LinkedHashMap<>();
        caps.put(GRP_SIB1, 12);      // 6.0 pts
        caps.put(GRP_UE_CAP, 14);    // 7.0 pts
        caps.put(GRP_PUCCH, 14);     // 7.0 pts
        caps.put(GRP_PUSCH, 12);     // 6.0 pts
        caps.put(GRP_PDSCH, 16);     // 8.0 pts
        caps.put(GRP_MAC_RRC, 12);   // 6.0 pts
        caps.put(GRP_CSI_SRS, 14);   // 7.0 pts (allows ZP-CSI-RS + SRS + Aperiodic CSI)
        caps.put(GRP_SCELL_AUX, 2);  // 1.0 pt max SCell aux
        GROUP_CAPS_HALF_POINTS = Collections.unmodifiableMap(caps);
    }

    public static final class RuleDef {
        public final String id;
        public final String vendor;
        public final String rat; // "NR" or "LTE"
        public final FreqRange requiredFreqRange; // ANY if Unrestricted
        public final CellRole role;
        public final String group;
        public final int defaultHalfPoints;
        public final boolean isStrong;
        public final boolean requiresPrimaryEvidence;

        public RuleDef(String id, String vendor, String rat, FreqRange requiredFreqRange,
                       CellRole role, String group, int defaultHalfPoints,
                       boolean isStrong, boolean requiresPrimaryEvidence) {
            this.id = id;
            this.vendor = vendor;
            this.rat = rat;
            this.requiredFreqRange = requiredFreqRange;
            this.role = role;
            this.group = group;
            this.defaultHalfPoints = defaultHalfPoints;
            this.isStrong = isStrong;
            this.requiresPrimaryEvidence = requiresPrimaryEvidence;
        }
    }

    public static final Map<String, RuleDef> NR_RULES;

    static {
        Map<String, RuleDef> r = new LinkedHashMap<>();

        // Huawei
        put(r, "NR_HW_CAP_MAXCARRIER_SUL", "华为", FreqRange.ANY, CellRole.PCELL, GRP_UE_CAP, 12, true, false);
        put(r, "NR_HW_SIB1_SUL",           "华为", FreqRange.ANY, CellRole.PCELL, GRP_SIB1,   10, true, false);
        put(r, "NR_HW_PUCCH_F2_1_F3_3",    "华为", FreqRange.ANY, CellRole.PCELL, GRP_PUCCH,  10, true, false);
        put(r, "NR_HW_BETA_10_6_6_10_10",  "华为", FreqRange.ANY, CellRole.PCELL, GRP_PUSCH,  10, true, false);
        put(r, "NR_HW_MAC_COMBO",          "华为", FreqRange.ANY, CellRole.PCELL, GRP_MAC_RRC,10, true, false);
        put(r, "NR_HW_SETUP_RLF",          "华为", FreqRange.ANY, CellRole.PCELL, GRP_MAC_RRC, 6, false, false);
        put(r, "NR_HW_PDSCH_DMRS_T2_L2",   "华为", FreqRange.ANY, CellRole.PCELL, GRP_PDSCH,   4, false, false);
        put(r, "NR_HW_SIB1_P0",            "华为", FreqRange.ANY, CellRole.PCELL, GRP_SIB1,    4, false, false);
        put(r, "NR_HW_SIB1_MSG1",          "华为", FreqRange.ANY, CellRole.PCELL, GRP_SIB1,    2, false, false);

        // ZTE
        put(r, "NR_ZTE_PUCCH_LEGACY",      "中兴", FreqRange.ANY, CellRole.PCELL, GRP_PUCCH,  12, true, false);
        put(r, "NR_ZTE_PUCCH_NEW",         "中兴", FreqRange.ANY, CellRole.PCELL, GRP_PUCCH,  12, true, false);
        put(r, "NR_ZTE_BETA_9_7_7_14",     "中兴", FreqRange.ANY, CellRole.PCELL, GRP_PUSCH,  12, true, false);
        put(r, "NR_ZTE_SIB1_P0",           "中兴", FreqRange.ANY, CellRole.PCELL, GRP_SIB1,   10, true, false);
        put(r, "NR_ZTE_CAP_N95_N98_ONLY",  "中兴", FreqRange.ANY, CellRole.PCELL, GRP_UE_CAP, 10, true, false);
        put(r, "NR_ZTE_NZP_CSIRS_ID_SCRAM","中兴", FreqRange.ANY, CellRole.PCELL, GRP_CSI_SRS,10, true, false);
        put(r, "NR_ZTE_PUSCH_TPC_DISABLED","中兴", FreqRange.ANY, CellRole.PCELL, GRP_PUSCH,   6, false, false);
        put(r, "NR_ZTE_SIB1_MSG1",         "中兴", FreqRange.ANY, CellRole.PCELL, GRP_SIB1,    2, false, false);
        put(r, "NR_ZTE_SIB1_RANAC",        "中兴", FreqRange.ANY, CellRole.PCELL, GRP_SIB1,    2, false, false);
        put(r, "NR_ZTE_CAP_BANDS",         "中兴", FreqRange.ANY, CellRole.PCELL, GRP_UE_CAP,  2, false, false);

        // Ericsson
        put(r, "NR_ER_PDCCH_SCRAM_PCI_1008","爱立信", FreqRange.ANY, CellRole.PCELL, GRP_PDSCH,  16, true, false);
        put(r, "NR_ER_CAP_MFBI",            "爱立信", FreqRange.ANY, CellRole.PCELL, GRP_UE_CAP, 12, true, false);
        put(r, "NR_ER_CAP_OMIT_ENDC",       "爱立信", FreqRange.ANY, CellRole.PCELL, GRP_UE_CAP, 10, true, false);
        put(r, "NR_ER_SCG_SERVCELL_7",      "爱立信", FreqRange.ANY, CellRole.PSCELL,GRP_MAC_RRC,10, true, false);
        put(r, "NR_ER_PUCCH_SETS",          "爱立信", FreqRange.ANY, CellRole.PCELL, GRP_PUCCH,  10, true, false);
        put(r, "NR_ER_MAC_COMBO",           "爱立信", FreqRange.ANY, CellRole.PCELL, GRP_MAC_RRC,10, true, false);
        put(r, "NR_ER_SR_31",               "爱立信", FreqRange.ANY, CellRole.PCELL, GRP_PUCCH,   6, false, false);
        put(r, "NR_ER_ZP_CSIRS",            "爱立信", FreqRange.ANY, CellRole.PCELL, GRP_CSI_SRS, 6, false, false);
        put(r, "NR_ER_BETA_8_10_7",         "爱立信", FreqRange.ANY, CellRole.PCELL, GRP_PUSCH,   6, false, false);
        put(r, "NR_ER_SRS_COMBO",           "爱立信", FreqRange.ANY, CellRole.PCELL, GRP_CSI_SRS, 6, false, false);
        put(r, "NR_ER_SETUP_NO_PUCCH_PC",   "爱立信", FreqRange.ANY, CellRole.PCELL, GRP_PUCCH,   4, false, false);
        put(r, "NR_ER_PUSCH_ALPHA1",        "爱立信", FreqRange.ANY, CellRole.PCELL, GRP_PUSCH,   3, false, false);
        put(r, "NR_ER_CAP_RRC_SEG",         "爱立信", FreqRange.ANY, CellRole.PCELL, GRP_UE_CAP,  2, false, false);
        put(r, "NR_ER_APERIODIC_CSI",       "爱立信", FreqRange.ANY, CellRole.PCELL, GRP_CSI_SRS, 2, false, true);
        put(r, "NR_ER_SIB1_SINGLE_BEAM",    "爱立信", FreqRange.ANY, CellRole.PCELL, GRP_SIB1,    1, false, true);
        put(r, "NR_ER_SCELL_SCRAM_PCI_1008","爱立信", FreqRange.ANY, CellRole.SCELL, GRP_SCELL_AUX,1,false, true);

        // Datang
        put(r, "NR_DT_PUCCH_F3_6",          "大唐", FreqRange.ANY, CellRole.PCELL, GRP_PUCCH,  10, true, false);
        put(r, "NR_DT_CAP_MAXCARRIER_NOSUL","大唐", FreqRange.ANY, CellRole.PCELL, GRP_UE_CAP,  8, false, false);
        put(r, "NR_DT_SIB1_FULL_RESUME_ID", "大唐", FreqRange.ANY, CellRole.PCELL, GRP_SIB1,    4, false, false);
        put(r, "NR_DT_SIB1_P0",             "大唐", FreqRange.ANY, CellRole.PCELL, GRP_SIB1,    4, false, false);
        put(r, "NR_DT_SIB1_IMS",            "大唐", FreqRange.ANY, CellRole.PCELL, GRP_SIB1,    2, false, false);

        // Nokia
        put(r, "NR_NK_BETA_11_X_6_13",      "诺基亚", FreqRange.ANY, CellRole.PCELL, GRP_PUSCH,  12, true, false);
        put(r, "NR_NK_SR_8",                "诺基亚", FreqRange.ANY, CellRole.PCELL, GRP_PUCCH,   6, false, false);
        put(r, "NR_NK_SIB1_P0",             "诺基亚", FreqRange.ANY, CellRole.PCELL, GRP_SIB1,    5, false, false);
        put(r, "NR_NK_CAP_BANDS",           "诺基亚", FreqRange.ANY, CellRole.PCELL, GRP_UE_CAP,  3, false, false);
        put(r, "NR_NK_CAP_RRC_SEG",         "诺基亚", FreqRange.ANY, CellRole.PCELL, GRP_UE_CAP,  2, false, false);

        // Samsung
        put(r, "NR_SAM_PUCCH_FR1",          "三星", FreqRange.FR1, CellRole.PCELL, GRP_PUCCH,  12, true, false);
        put(r, "NR_SAM_PUCCH_FR2",          "三星", FreqRange.FR2, CellRole.PCELL, GRP_PUCCH,  12, true, false);
        put(r, "NR_SAM_PUCCH_SETS",         "三星", FreqRange.ANY, CellRole.PCELL, GRP_PUCCH,  12, true, false);
        put(r, "NR_SAM_BETA_7_7_7_11",      "三星", FreqRange.ANY, CellRole.PCELL, GRP_PUSCH,  12, true, false);
        put(r, "NR_SAM_MAC_COMBO",          "三星", FreqRange.ANY, CellRole.PCELL, GRP_MAC_RRC,10, true, false);
        put(r, "NR_SAM_SCG_SERVCELL_8",     "三星", FreqRange.ANY, CellRole.PSCELL,GRP_MAC_RRC,10, true, false);
        put(r, "NR_SAM_PDCCH_SCRAM_EQ_PCI", "三星", FreqRange.ANY, CellRole.PCELL, GRP_PDSCH,   4, false, false);
        put(r, "NR_SAM_PUSCH_ALPHA07",      "三星", FreqRange.ANY, CellRole.PCELL, GRP_PUSCH,   2, false, false);
        put(r, "NR_SAM_SCELL_SCRAM_EQ_PCI", "三星", FreqRange.ANY, CellRole.SCELL, GRP_SCELL_AUX,1,false, true);

        NR_RULES = Collections.unmodifiableMap(r);
    }

    private static void put(Map<String, RuleDef> map, String id, String vendor, FreqRange fr,
                            CellRole role, String group, int halfPoints, boolean strong, boolean reqPrimary) {
        map.put(id, new RuleDef(id, vendor, "NR", fr, role, group, halfPoints, strong, reqPrimary));
    }

    public static RuleDef get(String ruleId) {
        return NR_RULES.get(ruleId);
    }

    public static int groupCapHalfPoints(String group) {
        Integer cap = GROUP_CAPS_HALF_POINTS.get(group);
        return cap != null ? cap : 16;
    }

    private VendorRules() {}
}
