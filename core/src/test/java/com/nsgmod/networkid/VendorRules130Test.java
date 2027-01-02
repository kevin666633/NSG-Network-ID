package com.nsgmod.networkid;

import com.nsgmod.networkid.NetworkIdEngine.CellContext;
import com.nsgmod.networkid.NetworkIdEngine.ResultSnapshot;
import com.nsgmod.networkid.SignalingModels.ConfidenceLevel;
import com.nsgmod.networkid.SignalingModels.EvidenceItem;
import com.nsgmod.networkid.SignalingModels.VendorScore;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Verifies all 1.3.0 per-vendor rules (Huawei, ZTE, Ericsson, Datang, Nokia, Samsung, 4G),
 * group caps, deduplication, half-point competition matrix (#19-39, #48-52), and SCell aux gating.
 */
public class VendorRules130Test {
    private static final String HEAD = "NR5G RRC OTA Packet\n Physical Cell Id : 11\n Frequency : 504990\n";
    private static final String RRC = HEAD + "dl-dcch -> c1 -> rrcReconfiguration\n masterCellGroup\n";
    private static final CellContext C = new CellContext("46000", null, null, 504990, 11);

    @Test
    public void testHuaweiNewFeaturesAndBoundaries() {
        // 1. Beta 10/6/6/10/10
        NetworkIdEngine eBeta = new NetworkIdEngine();
        eBeta.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                RRC + "  spCellConfig\n   spCellConfigDedicated\n    uplinkConfig\n     initialUplinkBWP\n"
                        + "      pusch-Config -> setup\n       uci-OnPUSCH -> setup\n        betaOffsets -> semiStatic\n"
                        + "         betaOffsetACK-Index1 : 10\n         betaOffsetACK-Index2 : 6\n"
                        + "         betaOffsetACK-Index3 : 6\n         betaOffsetCSI-Part1-Index1 : 10\n"
                        + "         betaOffsetCSI-Part1-Index2 : 10\n"), C, 10L);
        assertEquals("华为", eBeta.getResult(C).nrVendor);

        // 2. MAC ms16/dB1/virtual in same mac-CellGroupConfig
        NetworkIdEngine eMac = new NetworkIdEngine();
        eMac.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                RRC + "  mac-CellGroupConfig\n   schedulingRequestConfig\n    schedulingRequestToAddModList\n"
                        + "     [0]\n      sr-ProhibitTimer : ms16\n   phr-Config -> setup\n"
                        + "    phr-Tx-PowerFactorChange : dB1\n    phr-ModeOtherCG : virtual\n"), C, 10L);
        assertEquals("华为", eMac.getResult(C).nrVendor);

        // 3. Same DMRS block type2/len2 gives 2.0 pts ("疑似华为" alone, never confirmed); split MappingTypeA+B does NOT match
        NetworkIdEngine eDmrsSplit = new NetworkIdEngine();
        eDmrsSplit.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                RRC + "  spCellConfig\n   spCellConfigDedicated\n    initialDownlinkBWP\n     pdsch-Config -> setup\n"
                        + "      dmrs-DownlinkForPDSCH-MappingTypeA -> setup\n       dmrs-Type : type2\n"
                        + "      dmrs-DownlinkForPDSCH-MappingTypeB -> setup\n       maxLength : len2\n"), C, 10L);
        assertNull(eDmrsSplit.getResult(C).nrVendor);

        NetworkIdEngine eDmrsSame = new NetworkIdEngine();
        eDmrsSame.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                RRC + "  spCellConfig\n   spCellConfigDedicated\n    initialDownlinkBWP\n     pdsch-Config -> setup\n"
                        + "      dmrs-DownlinkForPDSCH-MappingTypeA -> setup\n       dmrs-Type : type2\n       maxLength : len2\n"), C, 10L);
        assertEquals("疑似华为", eDmrsSame.getResult(C).nrVendor);

        // 4. RRCSetup direct rlf-TimersAndConstants (3.0 pts -> 疑似华为), NEVER triggered by RRCResume/RRCReconfiguration
        NetworkIdEngine eReconfRlf = new NetworkIdEngine();
        eReconfRlf.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                RRC + "  spCellConfig\n   rlf-TimersAndConstants -> setup\n"), C, 10L);
        assertNull(eReconfRlf.getResult(C).nrVendor);

        NetworkIdEngine eSetupRlf = new NetworkIdEngine();
        eSetupRlf.ingest(SignalingParser.parse("DL_CCCH / RRCSetup",
                HEAD + "rrcSetup\n masterCellGroup\n  spCellConfig\n   rlf-TimersAndConstants -> setup\n"), C, 10L);
        assertEquals("疑似华为", eSetupRlf.getResult(C).nrVendor);
    }

    @Test
    public void testZteNewFeaturesAndNzpCsiRsScaling() {
        // 1. Beta 9/7/7/14/14/14/14 & TPC disabled
        NetworkIdEngine eBeta = new NetworkIdEngine();
        eBeta.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                RRC + "  spCellConfig\n   spCellConfigDedicated\n    uplinkConfig\n     initialUplinkBWP\n"
                        + "      pusch-Config -> setup\n       pusch-PowerControl\n        tpc-Accumulation : disabled\n"
                        + "       uci-OnPUSCH -> setup\n        betaOffsets -> dynamic\n         [0]\n"
                        + "          betaOffsetACK-Index1 : 9\n          betaOffsetACK-Index2 : 7\n"
                        + "          betaOffsetACK-Index3 : 7\n          betaOffsetCSI-Part1-Index1 : 14\n"
                        + "          betaOffsetCSI-Part1-Index2 : 14\n          betaOffsetCSI-Part2-Index1 : 14\n"
                        + "          betaOffsetCSI-Part2-Index2 : 14\n"), C, 10L);
        assertEquals("中兴", eBeta.getResult(C).nrVendor);

        // 2. NZP-CSI-RS scaling by distinct active resources >= 36 with scramblingID == PCI + ID (1 -> 2.0, 2 -> 3.5, 3 -> 5.0 confirmed!)
        NetworkIdEngine eNzp = new NetworkIdEngine();
        // Resource ID 36 (11+36=47), duplicate ID 36 must NOT inflate count!
        eNzp.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                RRC + "  spCellConfig\n   spCellConfigDedicated\n    csi-MeasConfig -> setup\n"
                        + "     nzp-CSI-RS-ResourceToAddModList\n"
                        + "      [0]\n       nzp-CSI-RS-ResourceId : 36\n       scramblingID : 47\n"
                        + "      [1]\n       nzp-CSI-RS-ResourceId : 36\n       scramblingID : 47\n"
                        + "      [2]\n       nzp-CSI-RS-ResourceId : 10\n       scramblingID : 21\n"), C, 10L);
        ResultSnapshot s1 = eNzp.getResult(C);
        assertEquals("疑似中兴", s1.nrVendor);
        assertEquals(4, s1.nrScoreBreakdown.candidates.get(0).totalHalfPoints);

        // Add 2nd valid ID 40 (11+40=51) -> 3.5 pts (7 half-pts)
        eNzp.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                RRC + "  spCellConfig\n   spCellConfigDedicated\n    csi-MeasConfig -> setup\n"
                        + "     nzp-CSI-RS-ResourceToAddModList\n"
                        + "      [0]\n       nzp-CSI-RS-ResourceId : 40\n       scramblingID : 51\n"), C, 20L);
        ResultSnapshot s2 = eNzp.getResult(C);
        assertEquals("疑似中兴", s2.nrVendor);
        assertEquals(7, s2.nrScoreBreakdown.candidates.get(0).totalHalfPoints);

        // Add 3rd valid ID 42 (11+42=53) -> 5.0 pts (10 half-pts, strong -> confirmed 中兴!)
        eNzp.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                RRC + "  spCellConfig\n   spCellConfigDedicated\n    csi-MeasConfig -> setup\n"
                        + "     nzp-CSI-RS-ResourceToAddModList\n"
                        + "      [0]\n       nzp-CSI-RS-ResourceId : 42\n       scramblingID : 53\n"), C, 30L);
        ResultSnapshot s3 = eNzp.getResult(C);
        assertEquals("中兴", s3.nrVendor);
        assertEquals(10, s3.nrScoreBreakdown.candidates.get(0).totalHalfPoints);

        // Release ID 42 -> drops back to 2 active IDs (3.5 pts -> 疑似中兴)
        eNzp.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                RRC + "  spCellConfig\n   spCellConfigDedicated\n    csi-MeasConfig -> setup\n"
                        + "     nzp-CSI-RS-ResourceToReleaseList\n      [0] : 42\n"), C, 40L);
        assertEquals("疑似中兴", eNzp.getResult(C).nrVendor);
    }

    @Test
    public void testNokiaBetaWithWildcardAndSr8AndEricssonSamsungScgAux() {
        // Nokia Beta 11/*/6/13/13/13/13 (even when ACK2 missing or arbitrary 99, ACK3=6 stays at index 2!)
        NetworkIdEngine eNk = new NetworkIdEngine();
        eNk.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                RRC + "  spCellConfig\n   spCellConfigDedicated\n    uplinkConfig\n     initialUplinkBWP\n"
                        + "      pucch-Config -> setup\n       schedulingRequestResourceToAddModList\n        [0]\n         resource : 8\n"
                        + "      pusch-Config -> setup\n       uci-OnPUSCH -> setup\n        betaOffsets -> semiStatic\n"
                        + "         betaOffsetACK-Index1 : 11\n         betaOffsetACK-Index2 : 99\n"
                        + "         betaOffsetACK-Index3 : 6\n         betaOffsetCSI-Part1-Index1 : 13\n"
                        + "         betaOffsetCSI-Part1-Index2 : 13\n         betaOffsetCSI-Part2-Index1 : 13\n"
                        + "         betaOffsetCSI-Part2-Index2 : 13\n"), C, 10L);
        assertEquals("诺基亚", eNk.getResult(C).nrVendor);

        // Ericsson SCG servCellIndex=7 (only in secondaryCellGroup!) + SCell aux gated on primary evidence
        NetworkIdEngine eErScg = new NetworkIdEngine();
        eErScg.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                HEAD + "dl-dcch -> c1 -> rrcReconfiguration\n secondaryCellGroup\n"
                        + "  spCellConfig\n   servCellIndex : 7\n"
                        + "  sCellToAddModList\n   [0]\n    sCellIndex : 1\n    sCellConfigCommon\n     physCellId : 50\n"
                        + "    sCellConfigDedicated\n     pdcch-DMRS-ScramblingID : 1058\n"), C, 10L);
        assertEquals("爱立信", eErScg.getResult(C).nrVendor);
        assertTrue(eErScg.getResult(C).nrEvidence.toString().contains("SCell#1"));

        // SCell aux ALONE without primary evidence must NOT identify vendor
        NetworkIdEngine eScellOnly = new NetworkIdEngine();
        eScellOnly.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                RRC + "  sCellToAddModList\n   [0]\n    sCellIndex : 1\n    sCellConfigCommon\n     physCellId : 50\n"
                        + "    sCellConfigDedicated\n     pdcch-DMRS-ScramblingID : 50\n"), C, 10L);
        assertNull(eScellOnly.getResult(C).nrVendor);

        // MCG servCellIndex=8 must NOT trigger Samsung SCG servCellIndex=8
        NetworkIdEngine eMcg8 = new NetworkIdEngine();
        eMcg8.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                RRC + "  spCellConfig\n   servCellIndex : 8\n"), C, 10L);
        assertNull(eMcg8.getResult(C).nrVendor);

        // Samsung SCG servCellIndex=8, MAC ms1/virtual (never confused with ms16), Beta 7/7/7/11/11/11/11, FR1 7/3/1/9
        NetworkIdEngine eSam = new NetworkIdEngine();
        eSam.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                HEAD + "dl-dcch -> c1 -> rrcReconfiguration\n secondaryCellGroup\n"
                        + "  mac-CellGroupConfig\n   schedulingRequestConfig\n    schedulingRequestToAddModList\n"
                        + "     [0]\n      sr-ProhibitTimer : ms1\n   phr-Config -> setup\n    phr-ModeOtherCG : virtual\n"
                        + "  spCellConfig\n   servCellIndex : 8\n   spCellConfigDedicated\n    uplinkConfig\n     initialUplinkBWP\n"
                        + "      pucch-Config -> setup\n       pucch-PowerControl\n"
                        + "        deltaF-PUCCH-f0 : 7\n        deltaF-PUCCH-f1 : 3\n        deltaF-PUCCH-f2 : 1\n        deltaF-PUCCH-f3 : 9\n"
                        + "       resourceSetToAddModList\n        [0]\n         pucch-ResourceSetId : 0\n         resourceList { 10, 11, 12, 13, 14, 15, 16, 17 }\n"
                        + "        [1]\n         pucch-ResourceSetId : 1\n         resourceList { 1, 2, 3, 4, 5, 6, 7, 8 }\n"
                        + "      pusch-Config -> setup\n       uci-OnPUSCH -> setup\n        betaOffsets -> semiStatic\n"
                        + "         betaOffsetACK-Index1 : 7\n         betaOffsetACK-Index2 : 7\n         betaOffsetACK-Index3 : 7\n"
                        + "         betaOffsetCSI-Part1-Index1 : 11\n         betaOffsetCSI-Part1-Index2 : 11\n"
                        + "         betaOffsetCSI-Part2-Index1 : 11\n         betaOffsetCSI-Part2-Index2 : 11\n"), C, 10L);
        ResultSnapshot sSam = eSam.getResult(C);
        assertEquals("三星", sSam.nrVendor);
        assertEquals(ConfidenceLevel.CONFIRMED, sSam.confidenceLevel);
    }

    @Test
    public void testScoringCompetitionMatrixCompare19To39And48To52() {
        String sibHw = "servingCellConfigCommon\n  p0-nominal : -100\n  p0-NominalWithGrant : -74\n";
        String sibNk = "servingCellConfigCommon\n  p0-nominal : -110\n  p0-NominalWithGrant : -100\n";
        String sibZte = "servingCellConfigCommon\n  p0-nominal : -76\n  p0-NominalWithGrant : -96\n";
        String alpha07 = RRC + "  spCellConfig\n   spCellConfigDedicated\n    uplinkConfig\n     initialUplinkBWP\n"
                + "      pusch-Config -> setup\n       pusch-PowerControl\n        p0-AlphaSets\n         [0]\n          alpha : alpha07\n";
        String alpha1 = alpha07.replace("alpha07", "alpha1");
        String dmrs = RRC + "  spCellConfig\n   spCellConfigDedicated\n    initialDownlinkBWP\n     pdsch-Config -> setup\n"
                + "      dmrs-DownlinkForPDSCH-MappingTypeA -> setup\n       dmrs-Type : type2\n       maxLength : len2\n";
        String pciEq = RRC + "  spCellConfig\n   spCellConfigDedicated\n    initialDownlinkBWP\n"
                + "     pdcch-Config -> setup\n      pdcch-DMRS-ScramblingID : 11\n";

        // 1. Nokia group: p0=-110/-100 preserves competition transparently instead of brittle override
        assertEquals("疑似诺基亚", runSample(sibNk, null).nrVendor);
        assertEquals("疑似诺基亚", runSample(sibNk, alpha1).nrVendor);
        assertEquals("诺基亚/华为", runSample(sibNk, dmrs).nrVendor);
        assertEquals("诺基亚/三星", runSample(sibNk, pciEq).nrVendor);
        assertEquals("疑似诺基亚", runSample(sibNk, alpha07).nrVendor);

        // 2. Huawei/Datang group: alpha07 MUST NOT suppress Huawei/Datang p0=-100/-74!
        assertEquals("华为/大唐", runSample(sibHw, null).nrVendor);
        assertEquals("华为/大唐", runSample(sibHw, alpha07).nrVendor);
        assertEquals("华为/大唐", runSample(sibHw, alpha1).nrVendor);
        assertEquals("华为/大唐/三星", runSample(sibHw, pciEq).nrVendor);

        // + msg1=8 + alpha07: Huawei 3.0 (p0+msg1) vs Datang 2.0 vs Samsung 1.0 -> leads Huawei ("疑似华为")
        ResultSnapshot hwPlusMsg1 = runSample(sibHw + "  msg1-FrequencyStart : 8\n", alpha07);
        assertEquals("疑似华为", hwPlusMsg1.nrVendor);
        boolean sawDatang = false;
        for (VendorScore vs : hwPlusMsg1.nrScoreBreakdown.candidates) {
            if ("大唐".equals(vs.vendor) && vs.totalHalfPoints > 0) sawDatang = true;
        }
        assertTrue("Datang baseline p0 score must not be wiped out", sawDatang);

        // 3. ZTE p0 group: strong ZTE survives single weak clue without losing confirmation
        assertEquals("中兴", runSample(sibZte, null).nrVendor);
        assertEquals("中兴", runSample(sibZte, pciEq).nrVendor);
        assertEquals("中兴", runSample(sibZte, dmrs).nrVendor);
    }

    private static ResultSnapshot runSample(String sibCommon, String rec) {
        NetworkIdEngine e = new NetworkIdEngine();
        e.setRatHint("NR-SA");
        e.ingest(SignalingParser.parse("SIB1", HEAD + "bcch-dl-sch -> c1 -> systemInformationBlockType1\n" + sibCommon), C, 100L);
        if (rec != null) {
            e.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration", rec), C, 110L);
        }
        return e.getResult(C);
    }
}
