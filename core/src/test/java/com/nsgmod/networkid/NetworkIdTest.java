package com.nsgmod.networkid;

import com.nsgmod.networkid.NetworkIdEngine.CellContext;
import com.nsgmod.networkid.NetworkIdEngine.ResultSnapshot;
import com.nsgmod.networkid.SignalingParser.ParsedSignaling;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class NetworkIdTest {

    // -----------------------------------------------------------------------
    // 1. LTE deltaFList-PUCCH all 6 vendor fingerprints
    // -----------------------------------------------------------------------

    @Test
    public void testLteAllSixVendors() {
        assertEquals("爱立信", parseLteVendor(
                "System Information: sib2,sib3",
                "uplinkPowerControlCommon\n"
                        + "  deltaFList-PUCCH\n"
                        + "    deltaF-PUCCH-Format1 : deltaF0 (1)\n"
                        + "    deltaF-PUCCH-Format1b : deltaF3 (1)\n"
                        + "    deltaF-PUCCH-Format2 : deltaF0 (1)\n"
                        + "    deltaF-PUCCH-Format2a : deltaF0 (1)\n"
                        + "    deltaF-PUCCH-Format2b : deltaF0 (1)\n"));

        assertEquals("华为", parseLteVendor(
                "System Information",
                "deltaFList-PUCCH {\n"
                        + "  deltaF-PUCCH-Format1 deltaF0,\n"
                        + "  deltaF-PUCCH-Format1b deltaF3,\n"
                        + "  deltaF-PUCCH-Format2 deltaF1,\n"
                        + "  deltaF-PUCCH-Format2a deltaF2,\n"
                        + "  deltaF-PUCCH-Format2b deltaF2\n"
                        + "}"));

        assertEquals("诺基亚/鼎桥", parseLteVendor(
                "SIB2",
                "deltaFList-PUCCH:\n"
                        + "  deltaF-PUCCH-Format1 = 0\n"
                        + "  deltaF-PUCCH-Format1b = 1\n"
                        + "  deltaF-PUCCH-Format2 = 0\n"
                        + "  deltaF-PUCCH-Format2a = 0\n"
                        + "  deltaF-PUCCH-Format2b = 0\n"));

        assertEquals("中兴", parseLteVendor(
                "SIB2",
                "deltaFList-PUCCH:\n"
                        + "  deltaF-PUCCH-Format1 : deltaF2 (2)\n"
                        + "  deltaF-PUCCH-Format1b : deltaF3 (1)\n"
                        + "  deltaF-PUCCH-Format2 : deltaF1 (2)\n"
                        + "  deltaF-PUCCH-Format2a : deltaF2 (2)\n"
                        + "  deltaF-PUCCH-Format2b : deltaF2 (2)\n"));

        assertEquals("诺基亚", parseLteVendor(
                "SIB2",
                "deltaFList-PUCCH:\n"
                        + "  deltaF-PUCCH-Format1 : deltaF2 (2)\n"
                        + "  deltaF-PUCCH-Format1b : deltaF3 (1)\n"
                        + "  deltaF-PUCCH-Format2 : deltaF-2 (0)\n"
                        + "  deltaF-PUCCH-Format2a : deltaF0 (1)\n"
                        + "  deltaF-PUCCH-Format2b : deltaF0 (1)\n"));

        assertEquals("三星", parseLteVendor(
                "SIB2",
                "deltaFList-PUCCH:\n"
                        + "  deltaF-PUCCH-Format1 : deltaF0\n"
                        + "  deltaF-PUCCH-Format1b : deltaF1\n"
                        + "  deltaF-PUCCH-Format2 : deltaF2\n"
                        + "  deltaF-PUCCH-Format2a : deltaF2\n"
                        + "  deltaF-PUCCH-Format2b : deltaF2\n"));
    }

    private static String parseLteVendor(String title, String body) {
        NetworkIdEngine engine = new NetworkIdEngine();
        CellContext ctx = new CellContext("46000", 1850, 100, null, null);
        engine.ingest(SignalingParser.parse(title, body), ctx);
        return engine.getResult(ctx).lteVendor;
    }

    // -----------------------------------------------------------------------
    // 2. All 5 NR vendors (Huawei, ZTE, Ericsson, Datang, Nokia)
    // -----------------------------------------------------------------------

    @Test
    public void testNrHuaweiCrossCheck() {
        NetworkIdEngine engine = new NetworkIdEngine();
        CellContext ctx = new CellContext("46000", null, null, 504990, 11);

        engine.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n"
                        + "  p0-nominal : -100\n"
                        + "  p0-NominalWithGrant : -74\n"
                        + "  msg1-FrequencyStart : 11\n"
                        + "  supplementaryUplink : {\n"
                        + "  }\n"), ctx);

        engine.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n"
                        + "  UE-CapabilityRequestFilterNR\n"
                        + "    frequencyBandListFilter\n"
                        + "      bandNR : 41\n"
                        + "      bandNR : 80\n"
                        + "      bandNR : 81\n"
                        + "      bandNR : 83\n"
                        + "  maxCarriersRequestedDL : 4\n"
                        + "  maxCarriersRequestedUL : 2\n"), ctx);

        engine.ingest(SignalingParser.parse("RRCSetup",
                "rrcSetup\n"
                        + "  masterCellGroup\n"
                        + "    pucch-PowerControl\n"
                        + "      deltaF-PUCCH-f2 : 1\n"
                        + "      deltaF-PUCCH-f3 : 3\n"), ctx);

        assertEquals("华为", engine.getResult(ctx).nrVendor);
    }

    @Test
    public void testNrZteWithoutSrsOrUlTxSwitch() {
        // Test ZTE via p0 (-76/-96, -76/-100, -76/-104 in both orders) + msg1-FrequencyStart
        int[][] zteP0Pairs = {
                {-76, -96},
                {-96, -76},
                {-76, -100},
                {-100, -76},
                {-76, -104},
                {-104, -76}
        };
        for (int i = 0; i < zteP0Pairs.length; i++) {
            NetworkIdEngine engine = new NetworkIdEngine();
            CellContext ctx = new CellContext("46001", null, null, 627264, 10 + i);
            engine.ingest(SignalingParser.parse("SIB1",
                    "servingCellConfigCommon\n"
                            + "  p0-nominal : " + zteP0Pairs[i][0] + "\n"
                            + "  p0-NominalWithGrant : " + zteP0Pairs[i][1] + "\n"
                            + "  msg1-FrequencyStart : 2\n"
                            + "  ranac : 1\n"), ctx);
            assertEquals("中兴", engine.getResult(ctx).nrVendor);
        }

        // Test ZTE via RRC Setup 0, -6, 7, 0, 0
        NetworkIdEngine engine2 = new NetworkIdEngine();
        CellContext ctx2 = new CellContext("46011", null, null, 633984, 55);
        engine2.ingest(SignalingParser.parse("RRCSetup",
                "rrcSetup\n"
                        + "  masterCellGroup\n"
                        + "    pucch-PowerControl\n"
                        + "      deltaF-PUCCH-f0 : 0\n"
                        + "      deltaF-PUCCH-f1 : -6\n"
                        + "      deltaF-PUCCH-f2 : 7\n"
                        + "      deltaF-PUCCH-f3 : 0\n"
                        + "      deltaF-PUCCH-f4 : 0\n"), ctx2);
        assertEquals("中兴", engine2.getResult(ctx2).nrVendor);
    }

    @Test
    public void testNrEricssonMfbiAndOmitEnDc() {
        NetworkIdEngine engine = new NetworkIdEngine();
        CellContext ctx = new CellContext("46001", null, null, 627264, 21);

        engine.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n"
                        + "  frequencyBandListFilter\n"
                        + "    bandNR : 14\n"
                        + "    bandNR : 28\n"
                        + "  omitEN-DC : true\n"
                        + "  rrc-SegAllowed-r16 : true\n"), ctx);

        engine.ingest(SignalingParser.parse("RRCSetup",
                "rrcSetup\n"
                        + "  masterCellGroup\n"
                        + "    spCellConfig\n"
                        + "      spCellConfigDedicated\n"
                        + "        uplinkConfig\n"), ctx);

        assertEquals("爱立信", engine.getResult(ctx).nrVendor);

        // Also test n41 + n90 MFBI
        NetworkIdEngine engine2 = new NetworkIdEngine();
        CellContext ctx2 = new CellContext("46000", null, null, 504990, 22);
        engine2.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n"
                        + "  frequencyBandListFilter\n"
                        + "    bandNR : 41\n"
                        + "    bandNR : 90\n"), ctx2);
        assertEquals("爱立信", engine2.getResult(ctx2).nrVendor);
    }

    @Test
    public void testNrDatangCrossCheck() {
        NetworkIdEngine engine = new NetworkIdEngine();
        CellContext ctx = new CellContext("46000", null, null, 504990, 31);

        engine.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n"
                        + "  p0-nominal : -100\n"
                        + "  p0-NominalWithGrant : -74\n"
                        + "  ims-EmergencySupport : true\n"), ctx);

        engine.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n"
                        + "  frequencyBandListFilter\n"
                        + "    bandNR : 41\n"
                        + "    bandNR : 78\n"
                        + "  maxCarriersRequestedDL : 2\n"), ctx);

        engine.ingest(SignalingParser.parse("RRCSetup",
                "rrcSetup\n"
                        + "  masterCellGroup\n"
                        + "    pucch-PowerControl\n"
                        + "      deltaF-PUCCH-f0 : 0\n"
                        + "      deltaF-PUCCH-f1 : 0\n"
                        + "      deltaF-PUCCH-f2 : 0\n"
                        + "      deltaF-PUCCH-f3 : 6\n"
                        + "      deltaF-PUCCH-f4 : 0\n"), ctx);

        assertEquals("大唐", engine.getResult(ctx).nrVendor);
    }

    @Test
    public void testNrNokiaCrossCheck() {
        NetworkIdEngine engine = new NetworkIdEngine();
        CellContext ctx = new CellContext("46000", null, null, 504990, 41);

        engine.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n"
                        + "  p0-nominal : -110\n"
                        + "  p0-NominalWithGrant : -100\n"), ctx);

        engine.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n"
                        + "  frequencyBandListFilter\n"
                        + "    bandNR : 26\n"
                        + "    bandNR : 65\n"
                        + "  rrc-SegAllowed-r16 : true\n"), ctx);

        assertEquals("诺基亚", engine.getResult(ctx).nrVendor);
    }

    // -----------------------------------------------------------------------
    // 3. CRITICAL regression tests: ZTE SRS & UL Tx Switch MUST NOT be used
    // -----------------------------------------------------------------------

    @Test
    public void testSrsAndUlTxSwitchIgnored() {
        // Case A: Only srs-SwitchingTimeRequest + uplinkTxSwitchRequest-r16 -> MUST be null (NOT ZTE!)
        NetworkIdEngine engineA = new NetworkIdEngine();
        CellContext ctxA = new CellContext("46000", null, null, 504990, 77);
        engineA.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n"
                        + "  UE-CapabilityRequestFilterNR\n"
                        + "    srs-SwitchingTimeRequest : true\n"
                        + "    uplinkTxSwitchRequest-r16 : true\n"
                        + "    frequencyBandListFilter\n"
                        + "      bandNR : 41\n"), ctxA);
        assertNull(engineA.getResult(ctxA).nrVendor);

        // Case B: Huawei UE Capability Enquiry that ALSO asks srs-SwitchingTimeRequest + uplinkTxSwitchRequest-r16
        NetworkIdEngine engineB = new NetworkIdEngine();
        CellContext ctxB = new CellContext("46000", null, null, 504990, 78);
        engineB.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n"
                        + "  UE-CapabilityRequestFilterNR\n"
                        + "    srs-SwitchingTimeRequest : true\n"
                        + "    uplinkTxSwitchRequest-r16 : true\n"
                        + "    maxCarriersRequestedDL : 4\n"
                        + "    maxCarriersRequestedUL : 2\n"
                        + "    frequencyBandListFilter\n"
                        + "      bandNR : 28\n"
                        + "      bandNR : 41\n"
                        + "      bandNR : 79\n"
                        + "      bandNR : 80\n"
                        + "      bandNR : 81\n"
                        + "      bandNR : 83\n"), ctxB);
        assertEquals("华为", engineB.getResult(ctxB).nrVendor);

        // Case C: Huawei SIB1 (p0=-100/-74, msg1=11) + UE Cap with srs + ulTxSwitch + n28/n41/n79 -> MUST NOT return ZTE
        NetworkIdEngine engineC = new NetworkIdEngine();
        CellContext ctxC = new CellContext("46000", null, null, 504990, 79);
        engineC.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n"
                        + "  p0-nominal : -100\n"
                        + "  p0-NominalWithGrant : -74\n"
                        + "  msg1-FrequencyStart : 11\n"), ctxC);
        engineC.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n"
                        + "  UE-CapabilityRequestFilterNR\n"
                        + "    srs-SwitchingTimeRequest : true\n"
                        + "    uplinkTxSwitchRequest-r16 : true\n"
                        + "    frequencyBandListFilter\n"
                        + "      bandNR : 28\n"
                        + "      bandNR : 41\n"
                        + "      bandNR : 79\n"), ctxC);
        String vendorC = engineC.getResult(ctxC).nrVendor;
        assertNotEquals("中兴", vendorC);
        assertNotEquals("疑似中兴", vendorC);
        assertEquals("疑似华为", vendorC);
    }

    // -----------------------------------------------------------------------
    // 4. Single weak clue -> suspected vendor ("疑似XX"); tie -> null; strong/combined -> confirmed
    // -----------------------------------------------------------------------

    @Test
    public void testZteOnlyN95N98SulBandRule() {
        // 1. n28+n41+n79+n95+n98 (only n95+n98 SUL) -> confirmed 中兴
        NetworkIdEngine eZte1 = new NetworkIdEngine();
        CellContext cZte1 = new CellContext("46000", null, null, 504990, 580);
        eZte1.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  frequencyBandListFilter\n"
                        + "    bandNR : 28\n    bandNR : 41\n    bandNR : 79\n"
                        + "    bandNR : 95\n    bandNR : 98\n"), cZte1);
        ResultSnapshot sZte1 = eZte1.getResult(cZte1);
        assertEquals("中兴", sZte1.nrVendor);
        assertTrue(sZte1.nrEvidence.contains("能力查询SUL仅含n95+n98"));
        assertTrue(String.join("\n", sZte1.nrEvidence).contains("n28+n41+n79"));

        // 2. n1+n78+n95+n98 with maxCarriersRequestedDL -> confirmed 中兴
        NetworkIdEngine eZte2 = new NetworkIdEngine();
        CellContext cZte2 = new CellContext("46001", null, null, 627264, 581);
        eZte2.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  maxCarriersRequestedDL : 4\n  frequencyBandListFilter\n"
                        + "    bandNR : 1\n    bandNR : 78\n    bandNR : 95\n    bandNR : 98\n"), cZte2);
        ResultSnapshot sZte2 = eZte2.getResult(cZte2);
        assertEquals("中兴", sZte2.nrVendor);
        assertTrue(sZte2.nrEvidence.contains("能力查询SUL仅含n95+n98"));

        // 3. [1.3.0 Bugfix - Section 3.2] Extra SUL n80 alongside n95+n98: separate enquiries must NOT stitch;
        // single enquiry carrying BOTH maxCarriers + SUL n80 confirms 华为 (protected 6-pt strong rule).
        NetworkIdEngine eExtra = new NetworkIdEngine();
        CellContext cExtra = new CellContext("46000", null, null, 504990, 582);
        eExtra.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  frequencyBandListFilter\n"
                        + "    bandNR : 28\n    bandNR : 41\n    bandNR : 79\n"
                        + "    bandNR : 80\n    bandNR : 95\n    bandNR : 98\n"), cExtra);
        assertNull(eExtra.getResult(cExtra).nrVendor);
        eExtra.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  maxCarriersRequestedDL : 4\n"), cExtra);
        assertNull("Separate maxCarriers enquiry must NOT stitch with earlier SUL band enquiry",
                eExtra.getResult(cExtra).nrVendor);
        eExtra.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  maxCarriersRequestedDL : 4\n  frequencyBandListFilter\n"
                        + "    bandNR : 28\n    bandNR : 41\n    bandNR : 79\n"
                        + "    bandNR : 80\n    bandNR : 95\n    bandNR : 98\n"), cExtra);
        assertEquals("华为", eExtra.getResult(cExtra).nrVendor);

        // 4. [1.3.0 Bugfix - Section 3.2] Separate enquiries with n95 then n98 must NOT stitch into ZTE strong rule;
        // single enquiry with n95+n98 confirms 中兴, and single enquiry with maxCarriers+n83 confirms 华为.
        NetworkIdEngine eSplit = new NetworkIdEngine();
        CellContext cSplit = new CellContext("46000", null, null, 504990, 583);
        eSplit.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  frequencyBandListFilter\n    bandNR : 95\n"), cSplit);
        assertNull(eSplit.getResult(cSplit).nrVendor);
        eSplit.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  frequencyBandListFilter\n    bandNR : 98\n"), cSplit);
        assertNull("Separate n95 and n98 enquiries must NOT stitch into strong ZTE SUL combo",
                eSplit.getResult(cSplit).nrVendor);
        eSplit.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  frequencyBandListFilter\n    bandNR : 95\n    bandNR : 98\n"), cSplit);
        assertEquals("中兴", eSplit.getResult(cSplit).nrVendor);
        eSplit.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  frequencyBandListFilter\n    bandNR : 83\n"), cSplit);
        assertNull(eSplit.getResult(cSplit).nrVendor);
        eSplit.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  maxCarriersRequestedDL : 4\n  frequencyBandListFilter\n"
                        + "    bandNR : 83\n"), cSplit);
        assertEquals("华为", eSplit.getResult(cSplit).nrVendor);

        // 5. n95+n98 still suppresses Datang's no-SUL scoring
        NetworkIdEngine eNoDt = new NetworkIdEngine();
        CellContext cNoDt = new CellContext("46000", null, null, 504990, 584);
        eNoDt.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  ims-EmergencySupport : true\n"), cNoDt);
        eNoDt.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  maxCarriersRequestedDL : 4\n  frequencyBandListFilter\n"
                        + "    bandNR : 95\n    bandNR : 98\n"), cNoDt);
        assertEquals("中兴", eNoDt.getResult(cNoDt).nrVendor);
    }

    @Test
    public void testWeakCluesAloneYieldSuspectedVendor() {
        // [1.3.0 Rule Update - Section V.5] Single-beam SSB alone is auxiliary only and requires
        // independent primary Ericsson evidence (1.2.4 baseline yielded "疑似爱立信" without primary clue).
        String[][] weakSib1Cases = {
                {"servingCellConfigCommon\n  ranac : 12\n", "疑似中兴"},
                {"servingCellConfigCommon\n  ssb-PositionsInBurst\n    inOneGroup : '10000000'B\n", null},
                {"servingCellConfigCommon\n  ims-EmergencySupport : true\n", "疑似大唐"},
                {"servingCellConfigCommon\n  msg1-FrequencyStart : 11\n", "疑似华为"},
                {"servingCellConfigCommon\n  msg1-FrequencyStart : 2\n", "疑似中兴"},
                {"servingCellConfigCommon\n  p0-NominalWithGrant : -74\n", "疑似华为"}
        };
        for (int i = 0; i < weakSib1Cases.length; i++) {
            NetworkIdEngine engine = new NetworkIdEngine();
            CellContext ctx = new CellContext("46000", null, null, 504990, 90 + i);
            engine.ingest(SignalingParser.parse("SIB1", weakSib1Cases[i][0]), ctx);
            ResultSnapshot snap = engine.getResult(ctx);
            assertEquals(weakSib1Cases[i][1], snap.nrVendor);
        }
        // Control: single-beam WITH independent primary Ericsson clue (e.g. omitEN-DC) retains "SSB仅单波束"
        NetworkIdEngine erWithBeam = new NetworkIdEngine();
        CellContext cErBeam = new CellContext("46000", null, null, 504990, 97);
        erWithBeam.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  ssb-PositionsInBurst\n    inOneGroup : '10000000'B\n"), cErBeam);
        erWithBeam.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  omitEN-DC : true\n"), cErBeam);
        assertEquals("爱立信", erWithBeam.getResult(cErBeam).nrVendor);
        assertTrue(erWithBeam.getResult(cErBeam).nrEvidence.contains("SSB仅单波束"));

        NetworkIdEngine nokiaBandOnly = new NetworkIdEngine();
        CellContext ctxNokia = new CellContext("46000", null, null, 504990, 98);
        nokiaBandOnly.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  frequencyBandListFilter\n    bandNR : 26\n"), ctxNokia);
        assertEquals("疑似诺基亚", nokiaBandOnly.getResult(ctxNokia).nrVendor);

        // rrc-SegAllowed-r16 alone ties Ericsson (+1) vs Nokia (+1) -> null
        NetworkIdEngine segOnly = new NetworkIdEngine();
        CellContext ctxSeg = new CellContext("46000", null, null, 504990, 99);
        segOnly.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  rrc-SegAllowed-r16 : true\n"), ctxSeg);
        assertNull(segOnly.getResult(ctxSeg).nrVendor);
    }

    @Test
    public void testStrongSingleCluesAndUpgradeToConfirmed() {
        // [1.3.0 Rule Update - Section V.5] Missing pucch-PowerControl requires explicit active pucch-Config
        // and alone gives 2.0 pts ("疑似爱立信", 1.2.4 baseline confirmed on bare uplinkConfig alone).
        NetworkIdEngine eSetupBare = new NetworkIdEngine();
        CellContext cSetupBare = new CellContext("46000", null, null, 504990, 109);
        eSetupBare.ingest(SignalingParser.parse("RRCSetup",
                "rrcSetup\n  masterCellGroup\n    spCellConfig\n      spCellConfigDedicated\n        uplinkConfig\n"), cSetupBare);
        assertNull(eSetupBare.getResult(cSetupBare).nrVendor);

        NetworkIdEngine eSetup = new NetworkIdEngine();
        CellContext cSetup = new CellContext("46000", null, null, 504990, 110);
        eSetup.ingest(SignalingParser.parse("RRCSetup",
                "rrcSetup\n  masterCellGroup\n    spCellConfig\n      spCellConfigDedicated\n        uplinkConfig\n"
                        + "          initialUplinkBWP\n            pucch-Config -> setup\n"), cSetup);
        assertEquals("疑似爱立信", eSetup.getResult(cSetup).nrVendor);

        // omitEN-DC : true alone -> confirmed 爱立信
        NetworkIdEngine eOmit = new NetworkIdEngine();
        CellContext cOmit = new CellContext("46000", null, null, 504990, 111);
        eOmit.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  omitEN-DC : true\n"), cOmit);
        assertEquals("爱立信", eOmit.getResult(cOmit).nrVendor);

        // SIB1 supplementaryUplink alone -> confirmed 华为
        NetworkIdEngine eSibSul = new NetworkIdEngine();
        CellContext cSibSul = new CellContext("46000", null, null, 504990, 112);
        eSibSul.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  supplementaryUplink : {}\n"), cSibSul);
        assertEquals("华为", eSibSul.getResult(cSibSul).nrVendor);

        // [1.3.0 Bugfix - Section 3.2] SUL band (n80) alone -> null; separate maxCarriers alone -> must NOT stitch;
        // single UECapabilityEnquiry carrying BOTH maxCarriers + SUL band (n80) confirms 华为 alone (6-pt strong).
        NetworkIdEngine eCapSul = new NetworkIdEngine();
        CellContext cCapSul = new CellContext("46000", null, null, 504990, 113);
        eCapSul.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  frequencyBandListFilter\n    bandNR : 80\n"), cCapSul);
        assertNull(eCapSul.getResult(cCapSul).nrVendor);
        eCapSul.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  maxCarriersRequestedDL : 4\n"), cCapSul);
        assertNull("Cross-enquiry maxCarriers + n80 must NOT confirm Huawei",
                eCapSul.getResult(cCapSul).nrVendor);
        eCapSul.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  maxCarriersRequestedDL : 4\n  frequencyBandListFilter\n    bandNR : 80\n"), cCapSul);
        assertEquals("华为", eCapSul.getResult(cCapSul).nrVendor);

        // Huawei p0 semantics: p0-nominal=-100 alone -> null; p0-NominalWithGrant=-74 alone -> 疑似华为
        NetworkIdEngine eHwP0Only = new NetworkIdEngine();
        CellContext cHwP0Only = new CellContext("46000", null, null, 504990, 116);
        eHwP0Only.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  p0-nominal : -100\n"), cHwP0Only);
        assertNull(eHwP0Only.getResult(cHwP0Only).nrVendor);

        NetworkIdEngine eHwGrantOnly = new NetworkIdEngine();
        CellContext cHwGrantOnly = new CellContext("46000", null, null, 504990, 117);
        eHwGrantOnly.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  p0-NominalWithGrant : -74\n"), cHwGrantOnly);
        ResultSnapshot sHwGrantOnly = eHwGrantOnly.getResult(cHwGrantOnly);
        assertEquals("疑似华为", sHwGrantOnly.nrVendor);
        assertTrue(sHwGrantOnly.nrEvidence.contains("p0-WithGrant=-74"));
        assertFalse(sHwGrantOnly.nrEvidence.contains("p0-nominal=-100"));

        NetworkIdEngine eHwMismatchP0 = new NetworkIdEngine();
        CellContext cHwMismatchP0 = new CellContext("46000", null, null, 504990, 118);
        eHwMismatchP0.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  p0-nominal : -76\n  p0-NominalWithGrant : -74\n"), cHwMismatchP0);
        assertNull(eHwMismatchP0.getResult(cHwMismatchP0).nrVendor);

        NetworkIdEngine eHwFullP0 = new NetworkIdEngine();
        CellContext cHwFullP0 = new CellContext("46000", null, null, 504990, 119);
        eHwFullP0.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  p0-nominal : -100\n  p0-NominalWithGrant : -74\n  msg1-FrequencyStart : 11\n"),
                cHwFullP0);
        ResultSnapshot sHwFullP0 = eHwFullP0.getResult(cHwFullP0);
        assertEquals("疑似华为", sHwFullP0.nrVendor);
        assertTrue(sHwFullP0.nrEvidence.contains("p0-nominal=-100, p0-WithGrant=-74"));

        // [1.3.0 Rule Update - Section V.3] p0-NominalWithGrant=-74 (2.0) + msg1=11 (1.0) = 3.0 pts
        // in single group SIB1 (< 5.0 confirmation min) -> "疑似华为"; confirmed with 2nd independent group.
        NetworkIdEngine eHwNoNominal = new NetworkIdEngine();
        CellContext cHwNoNominal = new CellContext("46000", null, null, 504990, 129);
        eHwNoNominal.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  p0-NominalWithGrant : -74\n  msg1-FrequencyStart : 11\n"),
                cHwNoNominal);
        ResultSnapshot sHwNoNominal = eHwNoNominal.getResult(cHwNoNominal);
        assertEquals("疑似华为", sHwNoNominal.nrVendor);
        assertTrue(sHwNoNominal.nrEvidence.contains("p0-WithGrant=-74"));
        eHwNoNominal.ingest(SignalingParser.parse("RRCSetup",
                "rrcSetup\n  masterCellGroup\n    pucch-PowerControl\n      deltaF-PUCCH-f2 : 1\n      deltaF-PUCCH-f3 : 3\n"),
                cHwNoNominal);
        assertEquals("华为", eHwNoNominal.getResult(cHwNoNominal).nrVendor);

        // [1.3.0 Rule Update - Section V.3] msg1=2 (1.0) + ranac=1 (1.0) = 2.0 pts (< 5.0) -> "疑似中兴";
        // confirmed with strong PUCCH or p0=-76/-96.
        NetworkIdEngine eZteUpgrade = new NetworkIdEngine();
        CellContext cZteUpgrade = new CellContext("46001", null, null, 627264, 114);
        eZteUpgrade.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  msg1-FrequencyStart : 2\n  ranac : 1\n"), cZteUpgrade);
        assertEquals("疑似中兴", eZteUpgrade.getResult(cZteUpgrade).nrVendor);
        eZteUpgrade.ingest(SignalingParser.parse("RRCReconfiguration",
                "dl-dcch -> c1 -> rrcReconfiguration\n  masterCellGroup\n    spCellConfig\n      spCellConfigDedicated\n        pucch-PowerControl\n          deltaF-PUCCH-f0 : 0\n          deltaF-PUCCH-f1 : -3\n          deltaF-PUCCH-f2 : 6\n          deltaF-PUCCH-f3 : 0\n          deltaF-PUCCH-f4 : 0\n"),
                cZteUpgrade);
        assertEquals("中兴", eZteUpgrade.getResult(cZteUpgrade).nrVendor);

        // p0=-100/-74 (Huawei=2, Datang=2) + single-beam (Ericsson=1) -> still "华为/大唐"
        NetworkIdEngine eTie = new NetworkIdEngine();
        CellContext cTie = new CellContext("46000", null, null, 504990, 115);
        eTie.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n"
                        + "  p0-nominal : -100\n"
                        + "  p0-NominalWithGrant : -74\n"
                        + "  ssb-PositionsInBurst\n    inOneGroup : '10000000'B\n"), cTie);
        assertEquals("华为/大唐", eTie.getResult(cTie).nrVendor);
    }

    @Test
    public void testZteUnicomTelecomBandHints() {
        // n1+n5+n8+n78 alone -> 疑似中兴 with exact band evidence
        NetworkIdEngine e15878 = new NetworkIdEngine();
        CellContext c15878 = new CellContext("46001", null, null, 627264, 120);
        e15878.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  frequencyBandListFilter\n"
                        + "    bandNR : 1\n    bandNR : 5\n    bandNR : 8\n    bandNR : 78\n"), c15878);
        ResultSnapshot s15878 = e15878.getResult(c15878);
        assertEquals("疑似中兴", s15878.nrVendor);
        String ev15878 = String.join("\n", s15878.nrEvidence);
        assertTrue(ev15878.contains("n1+n5+n8+n78"));
        assertFalse(ev15878.contains("n28+n41+n79"));

        // n1+n5+n78 alone -> 疑似中兴
        NetworkIdEngine e1578 = new NetworkIdEngine();
        CellContext c1578 = new CellContext("46011", null, null, 627264, 121);
        e1578.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  frequencyBandListFilter\n"
                        + "    bandNR : 1\n    bandNR : 5\n    bandNR : 78\n"), c1578);
        ResultSnapshot s1578 = e1578.getResult(c1578);
        assertEquals("疑似中兴", s1578.nrVendor);
        assertTrue(String.join("\n", s1578.nrEvidence).contains("n1+n5+n78"));

        // n1+n8+n78 alone -> 疑似中兴
        NetworkIdEngine e1878 = new NetworkIdEngine();
        CellContext c1878 = new CellContext("46001", null, null, 627264, 122);
        e1878.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  frequencyBandListFilter\n"
                        + "    bandNR : 1\n    bandNR : 8\n    bandNR : 78\n"), c1878);
        ResultSnapshot s1878 = e1878.getResult(c1878);
        assertEquals("疑似中兴", s1878.nrVendor);
        assertTrue(String.join("\n", s1878.nrEvidence).contains("n1+n8+n78"));

        // [1.3.0 Rule Update - Section V.3] n1+n5+n8+n78 (1.0) + msg1=2 (1.0) = 2.0 pts (< 5.0 min) -> "疑似中兴";
        // confirmed when adding strong ZTE evidence such as p0=-76/-96 or PUCCH 0/-3/6/0/0.
        e15878.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  msg1-FrequencyStart : 2\n"), c15878);
        assertEquals("疑似中兴", e15878.getResult(c15878).nrVendor);
        e15878.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  p0-nominal : -76\n  p0-NominalWithGrant : -96\n"), c15878);
        assertEquals("中兴", e15878.getResult(c15878).nrVendor);

        // Suppressed when Huawei maxCarriers + SUL is present
        NetworkIdEngine eHw = new NetworkIdEngine();
        CellContext cHw = new CellContext("46001", null, null, 627264, 123);
        eHw.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  maxCarriersRequestedDL : 4\n  frequencyBandListFilter\n"
                        + "    bandNR : 1\n    bandNR : 5\n    bandNR : 8\n    bandNR : 78\n    bandNR : 80\n"), cHw);
        assertEquals("华为", eHw.getResult(cHw).nrVendor);

        // Suppressed when Ericsson omitEN-DC is present
        NetworkIdEngine eEr = new NetworkIdEngine();
        CellContext cEr = new CellContext("46001", null, null, 627264, 124);
        eEr.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  omitEN-DC : true\n  frequencyBandListFilter\n"
                        + "    bandNR : 1\n    bandNR : 5\n    bandNR : 8\n    bandNR : 78\n"), cEr);
        assertEquals("爱立信", eEr.getResult(cEr).nrVendor);

        // ZTE Unicom N05 (n1+n5+n8+n26+n28+n78): n26 alongside n8 without n65 must NOT suppress ZTE
        NetworkIdEngine eZteN05 = new NetworkIdEngine();
        CellContext cZteN05 = new CellContext("46001", null, null, 176190, 560);
        eZteN05.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  frequencyBandListFilter\n"
                        + "    bandNR : 1\n    bandNR : 5\n    bandNR : 8\n"
                        + "    bandNR : 26\n    bandNR : 28\n    bandNR : 78\n"), cZteN05);
        assertEquals("疑似中兴", eZteN05.getResult(cZteN05).nrVendor);

        // Suppressed when Nokia n65 is present (real Nokia Telecom N78: 1,5,26,65,66,77,78)
        NetworkIdEngine eNkReal = new NetworkIdEngine();
        CellContext cNkReal = new CellContext("46011", null, null, 627264, 665);
        eNkReal.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  frequencyBandListFilter\n"
                        + "    bandNR : 1\n    bandNR : 5\n    bandNR : 26\n    bandNR : 65\n"
                        + "    bandNR : 66\n    bandNR : 77\n    bandNR : 78\n"), cNkReal);
        assertEquals("疑似诺基亚", eNkReal.getResult(cNkReal).nrVendor);

        // Suppressed when Nokia bandNR : 65 is present alongside n1+n5+n8+n78
        NetworkIdEngine eNk = new NetworkIdEngine();
        CellContext cNk = new CellContext("46001", null, null, 627264, 125);
        eNk.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  frequencyBandListFilter\n"
                        + "    bandNR : 1\n    bandNR : 5\n    bandNR : 8\n    bandNR : 78\n    bandNR : 65\n"), cNk);
        assertEquals("疑似诺基亚", eNk.getResult(cNk).nrVendor);

        // Real Ericsson Unicom N78 (1,5,26,65,66,77,78 + omitEN-DC + rrc-SegAllowed) -> 爱立信
        NetworkIdEngine eErCu = new NetworkIdEngine();
        CellContext cErCu = new CellContext("46001", null, null, 627264, 97);
        eErCu.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  frequencyBandListFilter\n"
                        + "    bandNR : 1\n    bandNR : 5\n    bandNR : 26\n    bandNR : 65\n"
                        + "    bandNR : 66\n    bandNR : 77\n    bandNR : 78\n"
                        + "  omitEN-DC : true\n  rrc-SegAllowed-r16 : enabled\n"), cErCu);
        assertEquals("爱立信", eErCu.getResult(cErCu).nrVendor);
    }

    // -----------------------------------------------------------------------
    // 5. Other 5G configuration features
    // -----------------------------------------------------------------------

    @Test
    public void testHighSpeedRailDetection() {
        NetworkIdEngine e1 = new NetworkIdEngine();
        CellContext c1 = new CellContext("46000", null, null, 504990, 1);
        e1.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  highSpeedMeasFlag-r16 : true\n"), c1);
        assertEquals("是", e1.getResult(c1).hsr);

        NetworkIdEngine e2 = new NetworkIdEngine();
        e2.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  rach-ConfigCommon\n    restrictedSetConfig : restrictedSetTypeB\n"), c1);
        assertEquals("疑似", e2.getResult(c1).hsr);

        NetworkIdEngine e3 = new NetworkIdEngine();
        e3.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  rach-ConfigCommon\n    restrictedSetConfig : restrictedSetTypeA\n"), c1);
        assertEquals("疑似", e3.getResult(c1).hsr);

        NetworkIdEngine e4 = new NetworkIdEngine();
        e4.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  rach-ConfigCommon\n    restrictedSetConfig : unrestrictedSet\n"), c1);
        assertNull(e4.getResult(c1).hsr);
    }

    @Test
    public void testTddSlotPatterns() {
        // 5 ms single cycle: 7D1S2U (6:4:4)
        ParsedSignaling p1 = SignalingParser.parse("SIB1",
                "tdd-UL-DL-ConfigurationCommon\n"
                        + "  referenceSubcarrierSpacing : kHz30\n"
                        + "  pattern1\n"
                        + "    dl-UL-TransmissionPeriodicity : ms5\n"
                        + "    nrofDownlinkSlots : 7\n"
                        + "    nrofDownlinkSymbols : 6\n"
                        + "    nrofUplinkSlots : 2\n"
                        + "    nrofUplinkSymbols : 4\n");
        assertEquals("8:2", p1.tddSlotPattern);

        // Dual 2.5 ms + 2.5 ms pattern: 3D1S1U + 2D1S2U (10:2:2)
        ParsedSignaling p2 = SignalingParser.parse("SIB1",
                "tdd-UL-DL-ConfigurationCommon\n"
                        + "  referenceSubcarrierSpacing : kHz30\n"
                        + "  pattern1\n"
                        + "    dl-UL-TransmissionPeriodicity : ms2p5\n"
                        + "    nrofDownlinkSlots : 3\n"
                        + "    nrofDownlinkSymbols : 10\n"
                        + "    nrofUplinkSlots : 1\n"
                        + "    nrofUplinkSymbols : 2\n"
                        + "  pattern2\n"
                        + "    dl-UL-TransmissionPeriodicity : ms2p5\n"
                        + "    nrofDownlinkSlots : 2\n"
                        + "    nrofDownlinkSymbols : 10\n"
                        + "    nrofUplinkSlots : 2\n"
                        + "    nrofUplinkSymbols : 2\n");
        assertEquals("7:3", p2.tddSlotPattern);

        // Dual pattern with different S ratios
        ParsedSignaling p3 = SignalingParser.parse("SIB1",
                "tdd-UL-DL-ConfigurationCommon\n"
                        + "  referenceSubcarrierSpacing : kHz30\n"
                        + "  pattern1\n"
                        + "    dl-UL-TransmissionPeriodicity : ms2p5\n"
                        + "    nrofDownlinkSlots : 3\n"
                        + "    nrofDownlinkSymbols : 10\n"
                        + "    nrofUplinkSlots : 1\n"
                        + "    nrofUplinkSymbols : 2\n"
                        + "  pattern2\n"
                        + "    dl-UL-TransmissionPeriodicity : ms2p5\n"
                        + "    nrofDownlinkSlots : 2\n"
                        + "    nrofDownlinkSymbols : 6\n"
                        + "    nrofUplinkSlots : 2\n"
                        + "    nrofUplinkSymbols : 4\n");
        assertEquals("7:3", p3.tddSlotPattern);
    }

    @Test
    public void testRedCapDetection() {
        ParsedSignaling bothOk = SignalingParser.parse("SIB1",
                "redCap-ConfigCommon-r17\n"
                        + "  cellBarredRedCap1Rx-r17 : notBarred\n"
                        + "  cellBarredRedCap2Rx-r17 : notBarred\n");
        assertEquals("支持", bothOk.redCapStatus);

        ParsedSignaling only2Rx = SignalingParser.parse("SIB1",
                "redCap-ConfigCommon-r17\n"
                        + "  cellBarredRedCap1Rx-r17 : barred\n"
                        + "  cellBarredRedCap2Rx-r17 : notBarred\n");
        assertEquals("仅2Rx", only2Rx.redCapStatus);

        ParsedSignaling only1Rx = SignalingParser.parse("SIB1",
                "redCap-ConfigCommon-r17\n"
                        + "  cellBarredRedCap1Rx-r17 : notBarred\n"
                        + "  cellBarredRedCap2Rx-r17 : barred\n");
        assertEquals("仅1Rx", only1Rx.redCapStatus);

        ParsedSignaling barred = SignalingParser.parse("SIB1",
                "redCap-ConfigCommon-r17\n"
                        + "  cellBarredRedCap1Rx-r17 : barred\n"
                        + "  cellBarredRedCap2Rx-r17 : barred\n");
        assertEquals("禁止", barred.redCapStatus);
    }

    @Test
    public void testSsbBeamCounts() {
        assertEquals(Integer.valueOf(4), SignalingParser.parse("SIB1",
                "ssb-PositionsInBurst\n  inOneGroup : '11110000'B\n").ssbBeamCount);

        assertEquals(Integer.valueOf(1), SignalingParser.parse("SIB1",
                "ssb-PositionsInBurst\n  inOneGroup : 10000000\n").ssbBeamCount);

        assertEquals(Integer.valueOf(4), SignalingParser.parse("SIB1",
                "ssb-PositionsInBurst\n  inOneGroup : 'F0'H\n").ssbBeamCount);

        assertEquals(Integer.valueOf(8), SignalingParser.parse("SIB1",
                "ssb-PositionsInBurst\n  inOneGroup : 0xFF\n").ssbBeamCount);

        assertEquals(Integer.valueOf(4), SignalingParser.parse("SIB1",
                "ssb-PositionsInBurst\n  inOneGroup : 11110000 (0xf0)\n").ssbBeamCount);

        assertEquals(Integer.valueOf(12), SignalingParser.parse("SIB1",
                "ssb-PositionsInBurst\n  inOneGroup : '11110000'B\n  groupPresence : '11100000'B\n").ssbBeamCount);
    }

    @Test
    public void testDssCrossCheck() {
        // 1. lte-CRS-ToMatchAround -> confirmed
        NetworkIdEngine e1 = new NetworkIdEngine();
        CellContext nrCtx = new CellContext("46000", null, null, 151600, 10);
        e1.ingest(SignalingParser.parse("RRCReconfiguration",
                "rrcReconfiguration\n  lte-CRS-ToMatchAround : setup\n"), nrCtx);
        assertEquals("是", e1.getResult(nrCtx).dss);

        // 2. NR frequencyShift7p5khz alone -> candidate ("疑似")
        NetworkIdEngine e2 = new NetworkIdEngine();
        e2.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  frequencyShift7p5khz : true\n"), nrCtx);
        assertEquals("疑似", e2.getResult(nrCtx).dss);

        // [1.3.0 Rule Update - Section IV.4] Unrelated LTE B3 1850 MBSFN must NOT upgrade NR n28 151600
        // (1.2.4 matched PLMN-only without checking RF spectrum overlap).
        CellContext lteNonOverlap = new CellContext("46000", 1850, 10, null, null);
        e2.ingest(SignalingParser.parse("SIB2",
                "mbsfn-SubframeConfigList\n  MBSFN-SubframeConfig\n    radioframeAllocationPeriod : n4\n"), lteNonOverlap);
        assertEquals("疑似", e2.getResult(nrCtx).dss);

        // 3b. Spectrum-overlapping LTE B28 (9210 = 758 MHz) with same PCI on same PLMN -> confirmed ("是")
        CellContext lteOverlap = new CellContext("46000", 9210, 10, null, null);
        e2.ingest(SignalingParser.parse("SIB2",
                "mbsfn-SubframeConfigList\n  MBSFN-SubframeConfig\n    radioframeAllocationPeriod : n4\n"), lteOverlap);
        assertEquals("是", e2.getResult(nrCtx).dss);

        // 4. LTE mbsfn-SubframeConfigList alone -> null
        CellContext lteCtx = new CellContext("46000", 9210, 10, null, null);
        NetworkIdEngine e3 = new NetworkIdEngine();
        e3.ingest(SignalingParser.parse("SIB2",
                "mbsfn-SubframeConfigList\n  MBSFN-SubframeConfig\n    radioframeAllocationPeriod : n4\n"), lteCtx);
        assertNull(e3.getResult(nrCtx).dss);

        // 5. Empty LTE mbsfn-SubframeConfigList (0 items) must NOT upgrade NR 7.5kHz to "是"
        NetworkIdEngine e4 = new NetworkIdEngine();
        e4.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  frequencyShift7p5khz : true\n"), nrCtx);
        e4.ingest(SignalingParser.parse("SIB2",
                "mbsfn-SubframeConfigList : 0 items\n"), lteCtx);
        assertEquals("疑似", e4.getResult(nrCtx).dss);
    }

    @Test
    public void testDl1024QamDistinguishesPdschVsPusch() {
        // UL pusch-Config qam1024 alone MUST NOT trigger DL 1024QAM
        ParsedSignaling ulOnly = SignalingParser.parse("RRCReconfiguration",
                "rrcReconfiguration\n"
                        + "  pusch-Config : setup\n"
                        + "    mcs-Table-r17 : qam1024\n");
        assertFalse(ulOnly.dl1024Qam);

        // DL pdsch-Config qam1024 (K&R braces)
        ParsedSignaling dlBraced = SignalingParser.parse("RRCReconfiguration",
                "rrcReconfiguration {\n"
                        + "  pdsch-Config setup : {\n"
                        + "    mcs-Table-r17 qam1024\n"
                        + "  }\n"
                        + "}\n");
        assertTrue(dlBraced.dl1024Qam);

        // DL pdsch-Config qam1024 (Allman braces)
        ParsedSignaling dlAllman = SignalingParser.parse("RRCReconfiguration",
                "rrcReconfiguration\n"
                        + "  pdsch-Config : setup\n"
                        + "  {\n"
                        + "    mcs-Table-r17 : qam1024\n"
                        + "  }\n");
        assertTrue(dlAllman.dl1024Qam);

        // Indented without braces: pdsch-Config has no 1024QAM, pusch-Config does -> false
        ParsedSignaling indentedMixed = SignalingParser.parse("RRCReconfiguration",
                "rrcReconfiguration\n"
                        + "  pdsch-Config : setup\n"
                        + "    mcs-Table : qam256\n"
                        + "  pusch-Config : setup\n"
                        + "    mcs-Table-r17 : qam1024\n");
        assertFalse(indentedMixed.dl1024Qam);
    }

    // -----------------------------------------------------------------------
    // 6. All 8 domestic 5G roaming PLMNs + non-roaming check
    // -----------------------------------------------------------------------

    @Test
    public void testDomestic5gRoamingPlmns() {
        String[][] cases = {
                {"46050", "移动→电信", "中国移动→中国电信"},
                {"460-50", "移动→电信", "中国移动→中国电信"},
                {"46051", "广电→电信", "中国广电→中国电信"},
                {"460-51", "广电→电信", "中国广电→中国电信"},
                {"46021", "电信→移动", "中国电信→中国移动"},
                {"46022", "联通→移动", "中国联通→中国移动"},
                {"46031", "移动→联通", "中国移动→中国联通"},
                {"46032", "广电→联通", "中国广电→中国联通"},
                {"46060", "电信→广电", "中国电信→中国广电"},
                {"46061", "联通→广电", "中国联通→中国广电"}
        };
        for (String[] c : cases) {
            assertEquals(c[1], NetworkIdEngine.lookupRoamingShort(c[0]));
            assertEquals(c[2], NetworkIdEngine.lookupRoamingFull(c[0]));
            ResultSnapshot roaming = new NetworkIdEngine().getResult(
                    new CellContext(c[0], null, null, null, null));
            assertEquals("异网漫游:" + c[1], roaming.formatCompactSummary("NR-SA"));
            assertTrue(roaming.formatDetailLines("NR-SA").contains("异网漫游：" + c[2]));
        }

        assertNull(NetworkIdEngine.lookupRoamingShort("46000"));
        assertNull(NetworkIdEngine.lookupRoamingShort("460-01"));
        assertNull(NetworkIdEngine.lookupRoamingShort("46011"));
        assertNull(NetworkIdEngine.lookupRoamingFull("46000"));
    }

    // -----------------------------------------------------------------------
    // 7. Same-cell isolation
    // -----------------------------------------------------------------------

    @Test
    public void testSameCellIsolation() {
        NetworkIdEngine engine = new NetworkIdEngine();
        CellContext cellA = new CellContext("46000", 1850, 101, 504990, 201);
        CellContext cellB = new CellContext("46000", 1850, 102, 504990, 202);

        engine.ingest(SignalingParser.parse("SIB2",
                "deltaFList-PUCCH\n"
                        + "  deltaF-PUCCH-Format1 : 0\n"
                        + "  deltaF-PUCCH-Format1b : 3\n"
                        + "  deltaF-PUCCH-Format2 : 1\n"
                        + "  deltaF-PUCCH-Format2a : 2\n"
                        + "  deltaF-PUCCH-Format2b : 2\n"), cellA);
        engine.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n"
                        + "  p0-nominal : -110\n"
                        + "  p0-NominalWithGrant : -100\n"
                        + "  highSpeedMeasFlag-r16 : true\n"), cellA);

        // [1.3.0 Rule Update - Section V.5] Standalone p0=-110/-100 gives calibratable 2.5 pts ("疑似诺基亚"),
        // confirming with SR 8 / Beta / band hint (1.2.4 gave flat 5 pts).
        assertEquals("华为", engine.getResult(cellA).lteVendor);
        assertEquals("疑似诺基亚", engine.getResult(cellA).nrVendor);
        assertEquals("是", engine.getResult(cellA).hsr);

        // Cell B must remain completely clean!
        ResultSnapshot snapB = engine.getResult(cellB);
        assertNull(snapB.lteVendor);
        assertNull(snapB.nrVendor);
        assertNull(snapB.hsr);
    }

    // -----------------------------------------------------------------------
    // 8. Result-only UI guarantee (NO ASN.1 field names or rules in UI strings)
    // -----------------------------------------------------------------------

    @Test
    public void testResultOnlyUiStringsContainNoFieldNamesOrRules() {
        NetworkIdEngine engine = new NetworkIdEngine();
        CellContext ctx = new CellContext("460-50", 1850, 10, 504990, 20);

        engine.ingest(SignalingParser.parse("SIB2",
                "deltaFList-PUCCH\n"
                        + "  deltaF-PUCCH-Format1 : 0\n"
                        + "  deltaF-PUCCH-Format1b : 3\n"
                        + "  deltaF-PUCCH-Format2 : 0\n"
                        + "  deltaF-PUCCH-Format2a : 0\n"
                        + "  deltaF-PUCCH-Format2b : 0\n"
                        + "mbsfn-SubframeConfigList\n"
                        + "  MBSFN-SubframeConfig\n"
                        + "    radioframeAllocationPeriod : n4\n"), ctx);

        engine.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n"
                        + "  p0-nominal : -100\n"
                        + "  p0-NominalWithGrant : -74\n"
                        + "  msg1-FrequencyStart : 11\n"
                        + "  supplementaryUplink : {}\n"
                        + "  highSpeedMeasFlag-r16 : true\n"
                        + "  frequencyShift7p5khz : true\n"
                        + "  ssb-PositionsInBurst\n    inOneGroup : '11110000'B\n"
                        + "  redCap-ConfigCommon-r17\n    cellBarredRedCap1Rx-r17 : notBarred\n    cellBarredRedCap2Rx-r17 : notBarred\n"
                        + "  tdd-UL-DL-ConfigurationCommon\n"
                        + "    referenceSubcarrierSpacing : kHz30\n"
                        + "    pattern1\n"
                        + "      dl-UL-TransmissionPeriodicity : ms5\n"
                        + "      nrofDownlinkSlots : 7\n"
                        + "      nrofDownlinkSymbols : 6\n"
                        + "      nrofUplinkSlots : 2\n"
                        + "      nrofUplinkSymbols : 4\n"), ctx);

        engine.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n"
                        + "  maxCarriersRequestedDL : 4\n"
                        + "  frequencyBandListFilter\n    bandNR : 80\n"), ctx);

        engine.ingest(SignalingParser.parse("RRCReconfiguration",
                "rrcReconfiguration\n  pdsch-Config : setup\n    mcs-Table-r17 : qam1024\n"), ctx);

        ResultSnapshot snap = engine.getResult(ctx);
        String summaryNsa = snap.formatCompactSummary("NR-NSA");
        String summarySa = snap.formatCompactSummary("NR-SA");
        List<String> details = snap.formatDetailLines("NR-NSA");

        assertNotNull(summaryNsa);
        assertNotNull(summarySa);
        assertFalse(details.isEmpty());

        StringBuilder allUi = new StringBuilder();
        allUi.append(summaryNsa).append('\n').append(summarySa).append('\n');
        String uiLower = allUi.toString().toLowerCase();

        String[] forbidden = {
                "deltaf", "p0-", "msg1", "highspeedmeasflag", "restrictedset",
                "tdd-ul-dl", "redcap-config", "ssb-positions", "frequencyshift",
                "mbsfn", "mcs-table", "maxcarriers", "omiten-dc", "rrc-seg",
                "srs-switching", "uplinktxswitch", "ranac", "supplementaryuplink",
                "ims-emergencysupport", "lte-crs", "inOneGroup".toLowerCase(),
                "notbarred", "pucch-powercontrol"
        };
        for (String token : forbidden) {
            assertFalse("UI output must not expose IE/rule token: " + token, uiLower.contains(token));
        }

        // Verify expected concise results are present
        assertTrue(summaryNsa.contains("设备方:LTE 爱立信 / NR 华为"));
        assertTrue(summaryNsa.contains("tdd配比:8:2"));
        assertTrue(summaryNsa.contains("8:2"));
        assertTrue(summaryNsa.contains("1024QAM"));
        assertTrue(summaryNsa.contains("高铁专网"));
        assertTrue(summaryNsa.contains("DSS"));
        assertTrue(summarySa.contains("1024QAM"));
        assertTrue(summarySa.contains("高铁专网"));
        assertTrue(summarySa.contains("DSS"));
        assertFalse(summaryNsa.contains("波束"));
        assertFalse(summaryNsa.contains("RedCap"));
        assertFalse(summaryNsa.contains("7D1S2U"));
        // [1.3.0 Policy Update - Section VII.4] Top banner remains concise without beams/RedCap/slot syntax,
        // while Details dialog displays SSB configured beams and RedCap 1Rx/2Rx status cleanly.
        String detailAll = String.join("\n", details);
        assertTrue(detailAll.contains("识别依据"));
        assertTrue(detailAll.contains("SSB波束"));
        assertTrue(detailAll.contains("RedCap"));
    }

    // -----------------------------------------------------------------------
    // 9. Real-world NSG v4.8.17 OTA SIB1 sample regression test
    // -----------------------------------------------------------------------

    @Test
    public void testRealNsg4817Sib1Sample() {
        String realSib1 =
                "NR5G RRC OTA Packet\n"
                        + " Version : 28\n"
                        + " NR RRC Release : 18.2.0\n"
                        + " Physical Cell Id : 2\n"
                        + " NR Global Cell Identity : 0x064f000a0e437003\n"
                        + " Frequency : 152650\n"
                        + " Sfn : 393256\n"
                        + " Pdu Number : BCCH_DL_SCH\n"
                        + "bcch-dl-sch -> c1 -> systemInformationBlockType1\n"
                        + " cellAccessRelatedInfo\n"
                        + "  plmn-IdentityInfoList\n"
                        + "   [0]\n"
                        + "    plmn-IdentityList\n"
                        + "     [0]\n"
                        + "      mcc\n"
                        + "       [0] : 4\n"
                        + "       [1] : 6\n"
                        + "       [2] : 0\n"
                        + "      mnc\n"
                        + "       [0] : 0\n"
                        + "       [1] : 0\n"
                        + " servingCellConfigCommon\n"
                        + "  uplinkConfigCommon\n"
                        + "   initialUplinkBWP\n"
                        + "    rach-ConfigCommon -> setup\n"
                        + "     rach-ConfigGeneric\n"
                        + "      msg1-FrequencyStart : 10\n"
                        + "     restrictedSetConfig : unrestrictedSet\n"
                        + "    pusch-ConfigCommon -> setup\n"
                        + "     p0-NominalWithGrant : -72\n"
                        + "    pucch-ConfigCommon -> setup\n"
                        + "     p0-nominal : -100\n"
                        + "  ssb-PositionsInBurst\n"
                        + "   inOneGroup : '00010000'B(16)\n"
                        + " nonCriticalExtension\n"
                        + "  nonCriticalExtension\n"
                        + "   nonCriticalExtension\n"
                        + "    redCap-ConfigCommon-r17\n"
                        + "     cellBarredRedCap-r17\n"
                        + "      cellBarredRedCap1Rx-r17 : notBarred\n"
                        + "      cellBarredRedCap2Rx-r17 : notBarred\n";

        ParsedSignaling parsed = SignalingParser.parse("SIB1", realSib1);
        assertTrue(parsed.isNrPacket);
        assertEquals(Integer.valueOf(2), parsed.packetPci);
        assertEquals(Integer.valueOf(152650), parsed.packetFrequency);
        assertEquals("46000", parsed.packetPlmn);

        NetworkIdEngine engine = new NetworkIdEngine();
        CellContext ctx = new CellContext(parsed.packetPlmn, null, null,
                parsed.packetFrequency, parsed.packetPci);
        engine.ingest(parsed, ctx);

        // [1.3.0 Policy Update - Section V.5 & VII.4] Single-beam without primary Ericsson clue
        // cannot stand alone as vendor evidence, while beam count and RedCap status remain visible.
        ResultSnapshot snap = engine.getResult(ctx);
        String sum = snap.formatCompactSummary("NR-SA");
        assertTrue(sum == null || (!sum.contains("波束") && !sum.contains("RedCap")));
        assertNull(snap.hsr);
        assertNull(snap.nrVendor);
        assertEquals("1波束", snap.ssbBeams);
        assertEquals("支持", snap.redCap);
    }

    @Test
    public void testBuilderAndSharing() {
        String sib1 = "bcch-dl-sch -> c1 -> systemInformationBlockType1\n"
                + " cellAccessRelatedInfo\n  plmn-IdentityInfoList\n   [0]\n    plmn-IdentityList\n"
                + "     [0]\n      mcc\n       [0] : 4\n       [1] : 6\n       [2] : 0\n"
                + "      mnc\n       [0] : 0\n       [1] : 0\n"
                + "     [1]\n      mcc\n       [0] : 4\n       [1] : 6\n       [2] : 0\n"
                + "      mnc\n       [0] : 1\n       [1] : 5\n"
                + " servingCellConfigCommon\n  p0-nominal : -100\n";
        ParsedSignaling ps = SignalingParser.parse("SIB1", "NR5G RRC OTA Packet\n" + sib1);
        assertEquals(java.util.Arrays.asList("46000", "46015"), ps.sib1Plmns);
        NetworkIdEngine engine = new NetworkIdEngine();
        engine.setRatHint("NR-SA");
        CellContext ctx = new CellContext("46000", null, null, 504990, 5);
        engine.ingest(ps, ctx);
        ResultSnapshot snap = engine.getResult(ctx);
        assertEquals("是", snap.shared);
        String summary = snap.formatCompactSummary("NR-SA");
        assertTrue(summary.contains("是否共享:是"));
        assertFalse(summary.contains("承建方"));

        // Unicom-first, not shared
        String uni = sib1.replace("[0] : 1\n       [1] : 5", "[0] : 0\n       [1] : 1")
                .replace("      mnc\n       [0] : 0\n       [1] : 0\n", "      mnc\n       [0] : 0\n       [1] : 1\n");
        NetworkIdEngine e2 = new NetworkIdEngine();
        e2.setRatHint("NR-SA");
        CellContext c2 = new CellContext("46001", null, null, 504990, 6);
        e2.ingest(SignalingParser.parse("SIB1", "NR5G RRC OTA Packet\n" + uni), c2);
        ResultSnapshot s2 = e2.getResult(c2);
        assertEquals("否", s2.shared);
        assertFalse(s2.formatCompactSummary("NR-SA").contains("承建方"));

        // Strict pair checks: only (46000 + 46015) or (46011 + 46001) report shared = "是"
        assertEquals("是", evalSharing("NR-SA", "46015", "46000").shared);
        assertEquals("是", evalSharing("NR-SA", "46001", "46011").shared);
        assertEquals("否", evalSharing("NR-SA", "46000", "46001").shared);
        assertEquals("否", evalSharing("NR-SA", "46002", "46015").shared);
        assertEquals("否", evalSharing("NR-SA", "46003", "46001").shared);
        assertEquals("否", evalSharing("NR-SA", "46000", "46011").shared);
        ResultSnapshot foreign = evalSharing("NR-SA", "44054", "44051");
        assertNull(foreign.shared);
        String foreignSummary = foreign.formatCompactSummary("NR-SA");
        assertTrue(foreignSummary == null || !foreignSummary.contains("是否共享"));
    }

    private static ResultSnapshot evalSharing(String rat, String plmn1, String plmn2) {
        StringBuilder sb = new StringBuilder("NR5G RRC OTA Packet\n"
                + "bcch-dl-sch -> c1 -> systemInformationBlockType1\n"
                + " cellAccessRelatedInfo\n  plmn-IdentityInfoList\n   [0]\n    plmn-IdentityList\n");
        String[] plmns = {plmn1, plmn2};
        for (int i = 0; i < plmns.length; i++) {
            String p = plmns[i];
            sb.append("     [").append(i).append("]\n")
                    .append("      mcc\n")
                    .append("       [0] : ").append(p.charAt(0)).append('\n')
                    .append("       [1] : ").append(p.charAt(1)).append('\n')
                    .append("       [2] : ").append(p.charAt(2)).append('\n')
                    .append("      mnc\n")
                    .append("       [0] : ").append(p.charAt(3)).append('\n')
                    .append("       [1] : ").append(p.charAt(4)).append('\n');
        }
        NetworkIdEngine engine = new NetworkIdEngine();
        engine.setRatHint(rat);
        CellContext ctx = new CellContext(plmn1, null, null, 504990, 99);
        engine.ingest(SignalingParser.parse("SIB1", sb.toString()), ctx, 1L);
        return engine.getResult(ctx);
    }

    // -----------------------------------------------------------------------
    // 10. Base station switch, MOCN sharing, handover, FDD/TDD & PCI collision
    // -----------------------------------------------------------------------

    @Test
    public void testMocnSharedSitePlmnMismatch() {
        // China Unicom SIM (460-01) camped on a Telecom-built shared tower (46011 + 46001)
        String sib1 = "NR5G RRC OTA Packet\n"
                + " Physical Cell Id : 123\n"
                + " Frequency : 627264\n"
                + "bcch-dl-sch -> c1 -> systemInformationBlockType1\n"
                + " cellAccessRelatedInfo\n"
                + "  plmn-IdentityInfoList\n"
                + "   [0]\n"
                + "    plmn-IdentityList\n"
                + "     [0]\n"
                + "      mcc\n"
                + "       [0] : 4\n"
                + "       [1] : 6\n"
                + "       [2] : 0\n"
                + "      mnc\n"
                + "       [0] : 1\n"
                + "       [1] : 1\n"
                + "   [1]\n"
                + "    plmn-IdentityList\n"
                + "     [0]\n"
                + "      mcc\n"
                + "       [0] : 4\n"
                + "       [1] : 6\n"
                + "       [2] : 0\n"
                + "      mnc\n"
                + "       [0] : 0\n"
                + "       [1] : 1\n"
                + " servingCellConfigCommon\n"
                + "  p0-nominal : -100\n"
                + "  p0-NominalWithGrant : -74\n"
                + "  tdd-UL-DL-ConfigurationCommon\n"
                + "   referenceSubcarrierSpacing : kHz30\n"
                + "   pattern1\n"
                + "    dl-UL-TransmissionPeriodicity : ms5\n"
                + "    nrofDownlinkSlots : 7\n"
                + "    nrofDownlinkSymbols : 6\n"
                + "    nrofUplinkSlots : 2\n"
                + "    nrofUplinkSymbols : 4\n";

        ParsedSignaling parsedSib1 = SignalingParser.parse("SIB1", sib1);
        assertEquals("46011", parsedSib1.packetPlmn);
        assertEquals(java.util.Arrays.asList("46011", "46001"), parsedSib1.sib1Plmns);

        ParsedSignaling parsedCap = SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n"
                        + "  maxCarriersRequestedDL : 4\n"
                        + "  frequencyBandListFilter\n"
                        + "    bandNR : 78\n"
                        + "    bandNR : 80\n");

        NetworkIdEngine engine = new NetworkIdEngine();
        engine.setRatHint("NR-SA");
        // SIB1 arrives with builder's PLMN (46011); UECap arrives with SIM's PLMN (46001)
        engine.ingest(parsedSib1, new CellContext("46011", null, null, 627264, 123), 100L);
        engine.ingest(parsedCap, new CellContext("46001", null, null, 627264, 123), 120L);

        // HeaderCGIFragment queries with Unicom SIM's PLMN (460-01)
        ResultSnapshot snap = engine.getResult(new CellContext("460-01", null, null, 627264, 123));
        assertEquals("华为", snap.nrVendor);
        assertEquals("8:2", snap.tddSlot);
        assertEquals("是", snap.shared);
        String summary = snap.formatCompactSummary("NR-SA");
        assertTrue(summary.contains("tdd配比:8:2"));
        assertFalse(summary.contains("承建方"));
        assertTrue(summary.contains("是否共享:是"));
    }

    @Test
    public void testConnectedModeHandoverUpdatesTargetCellNotSource() {
        String hoReconfig = "NR5G RRC OTA Packet\n"
                + " Physical Cell Id : 11\n"
                + " Frequency : 504990\n"
                + "dl-dcch -> c1 -> rrcReconfiguration\n"
                + " masterCellGroup\n"
                + "  spCellConfig\n"
                + "   reconfigurationWithSync\n"
                + "    spCellConfigCommon\n"
                + "     physCellId : 88\n"
                + "     downlinkConfigCommon\n"
                + "      frequencyInfoDL\n"
                + "       absoluteFrequencySSB : 627264\n"
                + "     uplinkConfigCommon\n"
                + "      initialUplinkBWP\n"
                + "       pucch-ConfigCommon -> setup\n"
                + "        p0-nominal : -110\n"
                + "       pusch-ConfigCommon -> setup\n"
                + "        p0-NominalWithGrant : -100\n"
                + "     tdd-UL-DL-ConfigurationCommon\n"
                + "      referenceSubcarrierSpacing : kHz30\n"
                + "      pattern1\n"
                + "       dl-UL-TransmissionPeriodicity : ms5\n"
                + "       nrofDownlinkSlots : 7\n"
                + "       nrofDownlinkSymbols : 6\n"
                + "       nrofUplinkSlots : 2\n"
                + "       nrofUplinkSymbols : 4\n"
                + "   spCellConfigDedicated\n"
                + "    pdsch-Config -> setup\n"
                + "     mcs-Table-r17 : qam1024\n"
                + "  sCellToAddModList\n"
                + "   [0]\n"
                + "    sCellConfigCommon\n"
                + "     physCellId : 99\n"
                + "     downlinkConfigCommon\n"
                + "      frequencyInfoDL\n"
                + "       absoluteFrequencySSB : 720000\n"
                + "     tdd-UL-DL-ConfigurationCommon\n"
                + "      referenceSubcarrierSpacing : kHz30\n"
                + "      pattern1\n"
                + "       dl-UL-TransmissionPeriodicity : ms2p5\n"
                + "       nrofDownlinkSlots : 2\n"
                + "       nrofDownlinkSymbols : 10\n"
                + "       nrofUplinkSlots : 2\n"
                + "       nrofUplinkSymbols : 2\n";

        ParsedSignaling parsedHo = SignalingParser.parse("DL_DCCH / RRCReconfiguration", hoReconfig);
        assertEquals(Integer.valueOf(11), parsedHo.packetPci);
        assertEquals(Integer.valueOf(88), parsedHo.targetNrPci);
        assertEquals(Integer.valueOf(627264), parsedHo.targetNrArfcn);
        assertEquals("8:2", parsedHo.tddSlotPattern);
        assertNotNull(parsedHo.tddSlotDetail);
        assertTrue(parsedHo.dl1024Qam);

        NetworkIdEngine engine = new NetworkIdEngine();
        engine.setRatHint("NR-SA");

        // Source cell A (504990:11) had TDD 7:3 and shared=是
        CellContext cellA = new CellContext("46000", null, null, 504990, 11);
        engine.ingest(SignalingParser.parse("SIB1",
                "NR5G RRC OTA Packet\n"
                        + "bcch-dl-sch -> c1 -> systemInformationBlockType1\n"
                        + " cellAccessRelatedInfo\n  plmn-IdentityInfoList\n   [0]\n    plmn-IdentityList\n"
                        + "     [0]\n      mcc\n       [0] : 4\n       [1] : 6\n       [2] : 0\n"
                        + "      mnc\n       [0] : 0\n       [1] : 0\n"
                        + "     [1]\n      mcc\n       [0] : 4\n       [1] : 6\n       [2] : 0\n"
                        + "      mnc\n       [0] : 1\n       [1] : 5\n"
                        + " servingCellConfigCommon\n"
                        + "  tdd-UL-DL-ConfigurationCommon\n"
                        + "   referenceSubcarrierSpacing : kHz30\n"
                        + "   pattern1\n"
                        + "    dl-UL-TransmissionPeriodicity : ms2p5\n"
                        + "    nrofDownlinkSlots : 3\n"
                        + "    nrofDownlinkSymbols : 10\n"
                        + "    nrofUplinkSlots : 1\n"
                        + "    nrofUplinkSymbols : 2\n"
                        + "   pattern2\n"
                        + "    dl-UL-TransmissionPeriodicity : ms2p5\n"
                        + "    nrofDownlinkSlots : 2\n"
                        + "    nrofDownlinkSymbols : 10\n"
                        + "    nrofUplinkSlots : 2\n"
                        + "    nrofUplinkSymbols : 2\n"), cellA, 100L);

        // Route HO command to target cell B (627264:88)
        CellContext cellB = new CellContext("46000", null, null, parsedHo.targetNrArfcn, parsedHo.targetNrPci);
        engine.ingest(parsedHo, cellB, 200L);

        // Source cell A must remain untouched (7:3, shared=是)
        ResultSnapshot snapA = engine.getResult(cellA);
        assertEquals("7:3", snapA.tddSlot);
        assertEquals("是", snapA.shared);

        // Target cell B immediately has its new TDD ratio (8:2) and Nokia p0 (-110/-100 -> 疑似诺基亚 in 1.3.0),
        // without leaking cell A's shared status!
        ResultSnapshot snapB = engine.getResult(cellB);
        assertEquals("8:2", snapB.tddSlot);
        assertEquals("疑似诺基亚", snapB.nrVendor);
        assertNull(snapB.shared);
    }

    @Test
    public void testScellAdditionDoesNotPolluteFddPcellTdd() {
        String scellAdd = "NR5G RRC OTA Packet\n"
                + " Physical Cell Id : 2\n"
                + " Frequency : 152650\n"
                + "dl-dcch -> c1 -> rrcReconfiguration\n"
                + " masterCellGroup\n"
                + "  sCellToAddModList\n"
                + "   [0]\n"
                + "    sCellConfigCommon\n"
                + "     physCellId : 55\n"
                + "     downlinkConfigCommon\n"
                + "      frequencyInfoDL\n"
                + "       absoluteFrequencySSB : 504990\n"
                + "     tdd-UL-DL-ConfigurationCommon\n"
                + "      referenceSubcarrierSpacing : kHz30\n"
                + "      pattern1\n"
                + "       dl-UL-TransmissionPeriodicity : ms5\n"
                + "       nrofDownlinkSlots : 7\n"
                + "       nrofDownlinkSymbols : 6\n"
                + "       nrofUplinkSlots : 2\n"
                + "       nrofUplinkSymbols : 4\n";

        ParsedSignaling parsed = SignalingParser.parse("DL_DCCH / RRCReconfiguration", scellAdd);
        assertNull(parsed.targetNrPci);
        assertNull(parsed.tddSlotPattern);
    }

    @Test
    public void testHandoverToFddClearsStaleTdd() {
        String fddHo = "NR5G RRC OTA Packet\n"
                + "dl-dcch -> c1 -> rrcReconfiguration\n"
                + " masterCellGroup\n"
                + "  spCellConfig\n"
                + "   reconfigurationWithSync\n"
                + "    spCellConfigCommon\n"
                + "     physCellId : 2\n"
                + "     downlinkConfigCommon\n"
                + "      frequencyInfoDL\n"
                + "       absoluteFrequencySSB : 152650\n"
                + "     uplinkConfigCommon\n"
                + "      initialUplinkBWP\n"
                + "       pucch-ConfigCommon -> setup\n"
                + "        p0-nominal : -100\n";

        ParsedSignaling parsed = SignalingParser.parse("DL_DCCH / RRCReconfiguration", fddHo);
        assertEquals(Integer.valueOf(2), parsed.targetNrPci);
        assertEquals(Integer.valueOf(152650), parsed.targetNrArfcn);
        assertNull(parsed.tddSlotPattern);
        assertTrue(parsed.explicitFdd);

        NetworkIdEngine engine = new NetworkIdEngine();
        CellContext ctx = new CellContext("46000", null, null, 152650, 2);
        // Simulate stale TDD on same key, then FDD handover arrives
        engine.ingest(SignalingParser.parse("SIB1",
                "tdd-UL-DL-ConfigurationCommon\n"
                        + "  referenceSubcarrierSpacing : kHz30\n"
                        + "  pattern1\n"
                        + "    dl-UL-TransmissionPeriodicity : ms5\n"
                        + "    nrofDownlinkSlots : 7\n"
                        + "    nrofDownlinkSymbols : 6\n"
                        + "    nrofUplinkSlots : 2\n"
                        + "    nrofUplinkSymbols : 4\n"), ctx, 100L);
        assertEquals("8:2", engine.getResult(ctx).tddSlot);

        engine.ingest(parsed, ctx, 200L);
        assertNull(engine.getResult(ctx).tddSlot);
        assertTrue(engine.getResult(ctx).explicitFdd);
    }

    @Test
    public void testNrNsaEmbeddedScgHandover() {
        String lteEmbeddedNr = "LTE RRC OTA Packet\n"
                + " Physical Cell Id : 100\n"
                + " Frequency : 1850\n"
                + "dl-dcch -> c1 -> rrcConnectionReconfiguration\n"
                + " nr-Config-r15 -> setup\n"
                + "  nr-SecondaryCellGroupConfig-r15\n"
                + "   dl-dcch -> c1 -> rrcReconfiguration\n"
                + "    secondaryCellGroup\n"
                + "     spCellConfig\n"
                + "      reconfigurationWithSync\n"
                + "       spCellConfigCommon\n"
                + "        physCellId : 300\n"
                + "        downlinkConfigCommon\n"
                + "         frequencyInfoDL\n"
                + "          absoluteFrequencySSB : 627264\n"
                + "        tdd-UL-DL-ConfigurationCommon\n"
                + "         referenceSubcarrierSpacing : kHz30\n"
                + "         pattern1\n"
                + "          dl-UL-TransmissionPeriodicity : ms5\n"
                + "          nrofDownlinkSlots : 7\n"
                + "          nrofDownlinkSymbols : 6\n"
                + "          nrofUplinkSlots : 2\n"
                + "          nrofUplinkSymbols : 4\n";

        ParsedSignaling parsed = SignalingParser.parse("DL_DCCH / RRCConnectionReconfiguration", lteEmbeddedNr);
        assertTrue(parsed.isLtePacket);
        assertTrue(parsed.isNrPacket);
        assertEquals(Integer.valueOf(100), parsed.packetPci);
        assertEquals(Integer.valueOf(1850), parsed.packetFrequency);
        assertEquals(Integer.valueOf(300), parsed.targetNrPci);
        assertEquals(Integer.valueOf(627264), parsed.targetNrArfcn);
        assertEquals("8:2", parsed.tddSlotPattern);
    }

    @Test
    public void testNonSib1PlmnDoesNotOverwriteSharingStatus() {
        String sib1 = "NR5G RRC OTA Packet\n"
                + "bcch-dl-sch -> c1 -> systemInformationBlockType1\n"
                + " cellAccessRelatedInfo\n  plmn-IdentityInfoList\n   [0]\n    plmn-IdentityList\n"
                + "     [0]\n      mcc\n       [0] : 4\n       [1] : 6\n       [2] : 0\n"
                + "      mnc\n       [0] : 1\n       [1] : 1\n"
                + "     [1]\n      mcc\n       [0] : 4\n       [1] : 6\n       [2] : 0\n"
                + "      mnc\n       [0] : 0\n       [1] : 1\n"
                + " servingCellConfigCommon\n  p0-nominal : -100\n";

        // A later RRCReconfiguration mentions a single plmn-Identity (NOT SIB1!)
        String reconfigWithSinglePlmn = "NR5G RRC OTA Packet\n"
                + "dl-dcch -> c1 -> rrcReconfiguration\n"
                + " someOtherIE\n"
                + "  plmn-Identity\n"
                + "   mcc\n"
                + "    [0] : 4\n"
                + "    [1] : 6\n"
                + "    [2] : 0\n"
                + "   mnc\n"
                + "    [0] : 0\n"
                + "    [1] : 1\n";

        ParsedSignaling pReconfig = SignalingParser.parse("DL_DCCH / RRCReconfiguration", reconfigWithSinglePlmn);
        assertTrue(pReconfig.sib1Plmns.isEmpty());

        NetworkIdEngine engine = new NetworkIdEngine();
        engine.setRatHint("NR-SA");
        CellContext ctx = new CellContext("46001", null, null, 627264, 5);
        engine.ingest(SignalingParser.parse("SIB1", sib1), ctx, 100L);
        engine.ingest(pReconfig, ctx, 200L);

        ResultSnapshot snap = engine.getResult(ctx);
        assertEquals("是", snap.shared);

        // dedicatedSIB1-Delivery inside RRCReconfiguration SHOULD extract target PLMNs
        String reconfigWithDedicatedSib1 = "NR5G RRC OTA Packet\n"
                + "dl-dcch -> c1 -> rrcReconfiguration\n"
                + " dedicatedSIB1-Delivery\n"
                + "  cellAccessRelatedInfo\n"
                + "   plmn-IdentityInfoList\n"
                + "    [0]\n"
                + "     plmn-IdentityList\n"
                + "      [0]\n"
                + "       mcc\n"
                + "        [0] : 4\n"
                + "        [1] : 6\n"
                + "        [2] : 0\n"
                + "       mnc\n"
                + "        [0] : 0\n"
                + "        [1] : 0\n"
                + "      [1]\n"
                + "       mcc\n"
                + "        [0] : 4\n"
                + "        [1] : 6\n"
                + "        [2] : 0\n"
                + "       mnc\n"
                + "        [0] : 1\n"
                + "        [1] : 5\n";
        ParsedSignaling pDed = SignalingParser.parse("DL_DCCH / RRCReconfiguration", reconfigWithDedicatedSib1);
        assertEquals(java.util.Arrays.asList("46000", "46015"), pDed.sib1Plmns);
    }

    @Test
    public void testNrSaDoesNotFallbackToStaleLteSharing() {
        String lteSib1 = "LTE RRC OTA Packet\n"
                + " Physical Cell Id : 100\n"
                + " Frequency : 1850\n"
                + "bcch-dl-sch -> c1 -> systemInformationBlockType1\n"
                + " cellAccessRelatedInfo\n"
                + "  plmn-IdentityList\n"
                + "   [0]\n"
                + "    plmn-Identity\n"
                + "     mcc\n"
                + "      [0] : 4\n"
                + "      [1] : 6\n"
                + "      [2] : 0\n"
                + "     mnc\n"
                + "      [0] : 1\n"
                + "      [1] : 1\n";

        NetworkIdEngine engine = new NetworkIdEngine();
        CellContext lteCell = new CellContext("46011", 1850, 100, null, null);
        engine.ingest(SignalingParser.parse("SIB1", lteSib1), lteCell, 100L);

        // Switched to NR-SA on a brand-new NR cell (627264:55), DataSource still has old LTE keys
        CellContext mixedCtx = new CellContext("46011", 1850, 100, 627264, 55);
        engine.setRatHint("NR-SA");
        ResultSnapshot saSnap = engine.getResult(mixedCtx);
        assertNull("NR-SA must not leak stale LTE sharing", saSnap.shared);

        // In NR-NSA, LTE IS the live anchor so LTE SIB1 sharing IS valid
        engine.setRatHint("NR-NSA");
        ResultSnapshot nsaSnap = engine.getResult(mixedCtx);
        assertEquals("否", nsaSnap.shared);
    }

    @Test
    public void testPciCollisionAndChronologicalOrdering() {
        String station1 = "NR5G RRC OTA Packet\n"
                + " Physical Cell Id : 11\n"
                + " Frequency : 504990\n"
                + "bcch-dl-sch -> c1 -> systemInformationBlockType1\n"
                + " cellAccessRelatedInfo\n"
                + "  plmn-IdentityInfoList\n"
                + "   [0]\n"
                + "    plmn-IdentityList\n"
                + "     [0]\n"
                + "      mcc\n       [0] : 4\n       [1] : 6\n       [2] : 0\n"
                + "      mnc\n       [0] : 0\n       [1] : 0\n"
                + "     [1]\n"
                + "      mcc\n       [0] : 4\n       [1] : 6\n       [2] : 0\n"
                + "      mnc\n       [0] : 1\n       [1] : 5\n"
                + "    cellIdentity : '000000000000000000000000000000000001'B\n"
                + " servingCellConfigCommon\n"
                + "  tdd-UL-DL-ConfigurationCommon\n"
                + "   referenceSubcarrierSpacing : kHz30\n"
                + "   pattern1\n"
                + "    dl-UL-TransmissionPeriodicity : ms2p5\n"
                + "    nrofDownlinkSlots : 3\n"
                + "    nrofDownlinkSymbols : 10\n"
                + "    nrofUplinkSlots : 1\n"
                + "    nrofUplinkSymbols : 2\n"
                + "   pattern2\n"
                + "    dl-UL-TransmissionPeriodicity : ms2p5\n"
                + "    nrofDownlinkSlots : 2\n"
                + "    nrofDownlinkSymbols : 10\n"
                + "    nrofUplinkSlots : 2\n"
                + "    nrofUplinkSymbols : 2\n";

        String station2 = "NR5G RRC OTA Packet\n"
                + " Physical Cell Id : 11\n"
                + " Frequency : 504990\n"
                + "bcch-dl-sch -> c1 -> systemInformationBlockType1\n"
                + " cellAccessRelatedInfo\n"
                + "  plmn-IdentityInfoList\n"
                + "   [0]\n"
                + "    plmn-IdentityList\n"
                + "     [0]\n"
                + "      mcc\n       [0] : 4\n       [1] : 6\n       [2] : 0\n"
                + "      mnc\n       [0] : 0\n       [1] : 0\n"
                + "    cellIdentity : '000000000000000000000000000000000010'B\n"
                + " servingCellConfigCommon\n"
                + "  tdd-UL-DL-ConfigurationCommon\n"
                + "   referenceSubcarrierSpacing : kHz30\n"
                + "   pattern1\n"
                + "    dl-UL-TransmissionPeriodicity : ms5\n"
                + "    nrofDownlinkSlots : 7\n"
                + "    nrofDownlinkSymbols : 6\n"
                + "    nrofUplinkSlots : 2\n"
                + "    nrofUplinkSymbols : 4\n";

        NetworkIdEngine engine = new NetworkIdEngine();
        engine.setRatHint("NR-SA");
        CellContext ctx = new CellContext("46000", null, null, 504990, 11);

        // Station 1 at t=100
        engine.ingest(SignalingParser.parse("SIB1", station1), ctx, 100L);
        ResultSnapshot s1 = engine.getResult(ctx);
        assertEquals("7:3", s1.tddSlot);
        assertEquals("是", s1.shared);

        // Station 2 reusing SAME ARFCN+PCI with DIFFERENT cellIdentity at t=200 -> cleanly replaces!
        engine.ingest(SignalingParser.parse("SIB1", station2), ctx, 200L);
        ResultSnapshot s2 = engine.getResult(ctx);
        assertEquals("8:2", s2.tddSlot);
        assertEquals("否", s2.shared);

        // Re-reading old Station 1 message at t=100 must NOT overwrite Station 2 (t=200)!
        engine.ingest(SignalingParser.parse("SIB1", station1), ctx, 100L);
        ResultSnapshot s2AfterOldClick = engine.getResult(ctx);
        assertEquals("8:2", s2AfterOldClick.tddSlot);
        assertEquals("否", s2AfterOldClick.shared);
    }

    @Test
    public void testAlternativeSib1PlmnFormatsAndOmittedMcc() {
        // LTE SIB1 with omitted MCC on second PLMN entry + braced inline format
        String lteBraced = "bcch-dl-sch -> c1 -> systemInformationBlockType1\n"
                + " cellAccessRelatedInfo {\n"
                + "   plmn-IdentityList {\n"
                + "     {\n"
                + "       plmn-Identity {\n"
                + "         mcc { 4, 6, 0 },\n"
                + "         mnc { 1, 1 }\n"
                + "       }\n"
                + "     },\n"
                + "     {\n"
                + "       plmn-Identity {\n"
                + "         mnc { 0, 1 }\n"
                + "       }\n"
                + "     }\n"
                + "   }\n"
                + " }\n";
        ParsedSignaling parsed = SignalingParser.parse("SIB1", lteBraced);
        assertEquals(SignalingParser.MessageKind.LTE_SIB1, parsed.kind);
        assertTrue(parsed.isLtePacket);
        assertFalse(parsed.isNrPacket);
        assertEquals(java.util.Arrays.asList("46011", "46001"), parsed.sib1Plmns);
    }

    // -----------------------------------------------------------------------
    // 11. Dedicated Ericsson RRC fingerprints (PDCCH PCI+1008, alpha1, SR/PUCCH/ZP-CSI-RS/Beta/SRS/MAC/CSI)
    // -----------------------------------------------------------------------

    @Test
    public void testEricssonPdcchScramblingOverridesNokiaP0() {
        // Japan KDDI N77 scenario: SIB1 p0=-110/-100 looks like Nokia (+5) first,
        // then RRCReconfiguration carries pdcch-DMRS-ScramblingID = PCI + 1008 (159 + 1008 = 1167)
        NetworkIdEngine engine = new NetworkIdEngine();
        engine.setRatHint("NR-SA");
        CellContext kddiCtx = new CellContext("44054", null, null, 635424, 159);

        engine.ingest(SignalingParser.parse("SIB1",
                "NR5G RRC OTA Packet\n"
                        + " Physical Cell Id : 159\n"
                        + " Frequency : 635424\n"
                        + "servingCellConfigCommon\n"
                        + "  p0-nominal : -110\n"
                        + "  p0-NominalWithGrant : -100\n"), kddiCtx, 100L);
        // [1.3.0 Rule Update - Section V.5] Nokia p0=-110/-100 starts at 2.5 pts ("疑似诺基亚")
        assertEquals("疑似诺基亚", engine.getResult(kddiCtx).nrVendor);

        engine.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "NR5G RRC OTA Packet\n"
                        + " Physical Cell Id : 159\n"
                        + " Frequency : 635424\n"
                        + "dl-dcch -> c1 -> rrcReconfiguration\n"
                        + " masterCellGroup\n"
                        + "  spCellConfig\n"
                        + "   spCellConfigDedicated\n"
                        + "    initialDownlinkBWP\n"
                        + "     pdcch-Config -> setup\n"
                        + "      searchSpacesToAddModList\n"
                        + "       [0]\n"
                        + "        pdcch-DMRS-ScramblingID : 1167\n"), kddiCtx, 200L);
        ResultSnapshot kddiSnap = engine.getResult(kddiCtx);
        assertEquals("爱立信", kddiSnap.nrVendor);
        assertTrue(kddiSnap.nrEvidence.contains("PDCCH扰码=PCI+1008 (1167)"));

        // Unicom n78: PCI 209 -> pdcch-DMRS-ScramblingID : 1217
        NetworkIdEngine cuEngine = new NetworkIdEngine();
        CellContext cuCtx = new CellContext("46001", null, null, 633984, 209);
        cuEngine.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "NR5G RRC OTA Packet\n"
                        + " Physical Cell Id : 209\n"
                        + "dl-dcch -> c1 -> rrcReconfiguration\n"
                        + " masterCellGroup\n"
                        + "  spCellConfig\n"
                        + "   spCellConfigDedicated\n"
                        + "    pdcch-Config -> setup\n"
                        + "     pdcch-DMRS-ScramblingID : 1217\n"), cuCtx);
        assertEquals("爱立信", cuEngine.getResult(cuCtx).nrVendor);

        // [1.3.0 Rule Update - Section V.5] Scrambling ID == PCI (209 == 209) triggers Samsung (+2.0 -> "疑似三星",
        // never Ericsson; 1.2.4 baseline had no Samsung rule so yielded null). Random 38125 alone remains null.
        NetworkIdEngine nonEricsson = new NetworkIdEngine();
        CellContext samCtx = new CellContext("46000", null, null, 504990, 209);
        nonEricsson.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "dl-dcch -> c1 -> rrcReconfiguration\n"
                        + " masterCellGroup\n"
                        + "  spCellConfig\n"
                        + "   spCellConfigDedicated\n"
                        + "    pdcch-Config -> setup\n"
                        + "     pdcch-DMRS-ScramblingID : 209\n"
                        + "     pdcch-DMRS-ScramblingID : 38125\n"), samCtx);
        assertEquals("疑似三星", nonEricsson.getResult(samCtx).nrVendor);

        NetworkIdEngine randomScramOnly = new NetworkIdEngine();
        CellContext rndCtx = new CellContext("46000", null, null, 504990, 209);
        randomScramOnly.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "dl-dcch -> c1 -> rrcReconfiguration\n"
                        + " masterCellGroup\n"
                        + "  spCellConfig\n"
                        + "   spCellConfigDedicated\n"
                        + "    pdcch-Config -> setup\n"
                        + "     pdcch-DMRS-ScramblingID : 38125\n"), rndCtx);
        assertNull(randomScramOnly.getResult(rndCtx).nrVendor);

        // SCell pdcch-DMRS-ScramblingID inside sCellToAddModList must NOT pollute PCell
        NetworkIdEngine scellIsolated = new NetworkIdEngine();
        CellContext pcellCtx = new CellContext("46000", null, null, 504990, 209);
        scellIsolated.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "dl-dcch -> c1 -> rrcReconfiguration\n"
                        + " masterCellGroup\n"
                        + "  sCellToAddModList\n"
                        + "   [0]\n"
                        + "    sCellConfigDedicated\n"
                        + "     pdcch-Config -> setup\n"
                        + "      pdcch-DMRS-ScramblingID : 1217\n"), pcellCtx);
        assertNull(scellIsolated.getResult(pcellCtx).nrVendor);
    }

    @Test
    public void testEricssonAlpha1AndDedicatedFingerprints() {
        // 1. alpha1 + low PUSCH p0 (-100) -> 疑似爱立信
        NetworkIdEngine eAlpha = new NetworkIdEngine();
        CellContext cAlpha = new CellContext("46001", null, null, 627264, 301);
        eAlpha.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  p0-NominalWithGrant : -100\n"), cAlpha);
        eAlpha.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "dl-dcch -> c1 -> rrcReconfiguration\n"
                        + " masterCellGroup\n"
                        + "  spCellConfig\n"
                        + "   spCellConfigDedicated\n"
                        + "    pusch-Config -> setup\n"
                        + "     pusch-PowerControl\n"
                        + "      p0-AlphaSets\n"
                        + "       [0]\n"
                        + "        alpha : alpha1\n"), cAlpha);
        ResultSnapshot sAlpha = eAlpha.getResult(cAlpha);
        assertEquals("疑似爱立信", sAlpha.nrVendor);
        assertTrue(sAlpha.nrEvidence.contains("PUSCH完全补偿路损(alpha1, p0=-100)"));

        // alpha1 + Huawei p0=-74 must NOT award Ericsson points
        NetworkIdEngine eHwAlpha = new NetworkIdEngine();
        CellContext cHwAlpha = new CellContext("46000", null, null, 504990, 302);
        eHwAlpha.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  p0-nominal : -100\n  p0-NominalWithGrant : -74\n"), cHwAlpha);
        eHwAlpha.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "dl-dcch -> c1 -> rrcReconfiguration\n"
                        + " pusch-PowerControl\n  p0-AlphaSets\n   [0]\n    alpha : alpha1\n"), cHwAlpha);
        assertEquals("华为/大唐", eHwAlpha.getResult(cHwAlpha).nrVendor);

        // Partial alpha (alpha08) suppresses alpha1
        NetworkIdEngine ePartial = new NetworkIdEngine();
        CellContext cPartial = new CellContext("46001", null, null, 627264, 303);
        ePartial.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  p0-NominalWithGrant : -100\n"), cPartial);
        ePartial.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "dl-dcch -> c1 -> rrcReconfiguration\n"
                        + " pusch-PowerControl\n  p0-AlphaSets\n   [0]\n    alpha : alpha08\n"), cPartial);
        assertNull(ePartial.getResult(cPartial).nrVendor);

        // 2. Aperiodic-only CSI + notConfigured alone -> null (no false positive)
        NetworkIdEngine eCsiOnly = new NetworkIdEngine();
        CellContext cCsiOnly = new CellContext("46001", null, null, 627264, 304);
        eCsiOnly.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "dl-dcch -> c1 -> rrcReconfiguration\n"
                        + " csi-ReportConfigToAddModList\n"
                        + "  [0]\n"
                        + "   reportConfigType -> aperiodic\n"
                        + "   timeRestrictionForChannelMeasurements : notConfigured\n"), cCsiOnly);
        assertNull(eCsiOnly.getResult(cCsiOnly).nrVendor);

        // 3. Dedicated fingerprints (SR31, PUCCH sets 0=0..7 & 1=8..9, ZP-CSI-RS, Beta 8/10/7, SRS, MAC, Aperiodic CSI)
        NetworkIdEngine eFull = new NetworkIdEngine();
        CellContext cFull = new CellContext("46001", null, null, 627264, 305);
        eFull.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "dl-dcch -> c1 -> rrcReconfiguration\n"
                        + " masterCellGroup\n"
                        + "  mac-CellGroupConfig\n"
                        + "   bsr-Config\n"
                        + "    retxBSR-Timer : sf1280\n"
                        + "   phr-Config -> setup\n"
                        + "    phr-PeriodicTimer : sf100\n"
                        + "    phr-ProhibitTimer : sf50\n"
                        + "    phr-Tx-PowerFactorChange : dB3\n"
                        + "    phr-ModeOtherCG : real\n"
                        + "   schedulingRequestConfig\n"
                        + "    schedulingRequestToAddModList\n"
                        + "     [0]\n"
                        + "      sr-ProhibitTimer : ms16\n"
                        + "  spCellConfig\n"
                        + "   spCellConfigDedicated\n"
                        + "    initialDownlinkBWP\n"
                        + "     zp-CSI-RS-ResourceToAddModList\n"
                        + "      [0]\n       zp-CSI-RS-ResourceId : 12\n"
                        + "      [1]\n       zp-CSI-RS-ResourceId : 13\n"
                        + "      [2]\n       zp-CSI-RS-ResourceId : 16\n"
                        + "      [3]\n       zp-CSI-RS-ResourceId : 17\n"
                        + "      [4]\n       zp-CSI-RS-ResourceId : 18\n"
                        + "      [5]\n       zp-CSI-RS-ResourceId : 19\n"
                        + "    uplinkConfig\n"
                        + "     initialUplinkBWP\n"
                        + "      pucch-Config -> setup\n"
                        + "       resourceSetToAddModList\n"
                        + "        [0]\n"
                        + "         pucch-ResourceSetId : 0\n"
                        + "         resourceList\n"
                        + "          [0] : 0\n          [1] : 1\n          [2] : 2\n          [3] : 3\n"
                        + "          [4] : 4\n          [5] : 5\n          [6] : 6\n          [7] : 7\n"
                        + "        [1]\n"
                        + "         pucch-ResourceSetId : 1\n"
                        + "         resourceList { 8, 9 }\n"
                        + "       schedulingRequestResourceToAddModList\n"
                        + "        [0]\n"
                        + "         resource : 31\n"
                        + "      pusch-Config -> setup\n"
                        + "       uci-OnPUSCH -> setup\n"
                        + "        betaOffsets -> semiStatic\n"
                        + "         betaOffsetACK-Index1 : 8\n"
                        + "         betaOffsetCSI-Part1-Index1 : 10\n"
                        + "         betaOffsetCSI-Part2-Index1 : 7\n"
                        + "      srs-Config -> setup\n"
                        + "       srs-ResourceToAddModList\n"
                        + "        [0]\n"
                        + "         transmissionComb -> n2\n"
                        + "         resourceMapping\n"
                        + "          startPosition : 4\n"
                        + "         sequenceId : 0\n"
                        + "    csi-MeasConfig -> setup\n"
                        + "     csi-ReportConfigToAddModList\n"
                        + "      [0]\n"
                        + "       reportConfigType -> aperiodic\n"
                        + "       timeRestrictionForChannelMeasurements : notConfigured\n"), cFull);
        ResultSnapshot sFull = eFull.getResult(cFull);
        assertEquals("爱立信", sFull.nrVendor);
        assertTrue(sFull.nrEvidence.contains("SR使用PUCCH资源31"));
        assertTrue(sFull.nrEvidence.contains("PUCCH资源集(集0=0-7, 集1=8-9)"));
        assertTrue(sFull.nrEvidence.contains("ZP-CSI-RS编号(12/13/16-23)"));
        assertTrue(sFull.nrEvidence.contains("Beta偏移(8/10/7)"));
        assertTrue(sFull.nrEvidence.contains("SRS配置(comb2/位置4/seqId 0)"));
        assertTrue(sFull.nrEvidence.contains("MAC参数组合(ms16/sf1280/sf100/sf50/dB3/real)"));
        assertTrue(sFull.nrEvidence.contains("仅非周期CSI且未开timeRestriction"));

        // Also test alternative Beta offsets layout (ACK1=8, ACK2=10, ACK3=7)
        ParsedSignaling altBeta = SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "betaOffsets\n  betaOffsetACK-Index1 : 8\n  betaOffsetACK-Index2 : 10\n  betaOffsetACK-Index3 : 7\n");
        assertTrue(altBeta.hasEricssonBetaOffsets);
    }

    // -----------------------------------------------------------------------
    // 12. Datang useFullResumeID & Ericsson Unicom n78 p0=-104 with alpha1
    // -----------------------------------------------------------------------

    @Test
    public void testDatangUseFullResumeIdAndEricssonP0Minus104() {
        // [1.3.0 Rule Update - Section V.5] useFullResumeID + ims-EmergencySupport alone cannot confirm Datang
        // (1.2.4 allowed SIB1 alone to confirm); yields "疑似大唐" until combined with UECap no-SUL or PUCCH f3=6.
        NetworkIdEngine eDtReal = new NetworkIdEngine();
        CellContext cDtReal = new CellContext("46000", null, null, 504990, 401);
        eDtReal.ingest(SignalingParser.parse("SIB1",
                "NR5G RRC OTA Packet\n"
                        + "servingCellConfigCommon\n"
                        + "  p0-nominal : -100\n"
                        + "  ssb-PositionsInBurst\n"
                        + "    inOneGroup : '10000000'B(128)\n"
                        + "  ims-EmergencySupport : true\n"
                        + "  useFullResumeID : true\n"), cDtReal);
        ResultSnapshot sDtReal = eDtReal.getResult(cDtReal);
        assertEquals("疑似大唐", sDtReal.nrVendor);
        assertTrue(sDtReal.nrEvidence.contains("SIB1 useFullResumeID=true"));
        assertTrue(sDtReal.nrEvidence.contains("SIB1 ims-EmergencySupport=true"));
        eDtReal.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  maxCarriersRequestedDL : 2\n  frequencyBandListFilter\n    bandNR : 41\n"), cDtReal);
        assertEquals("大唐", eDtReal.getResult(cDtReal).nrVendor);

        // useFullResumeID : true alone (+p0=-100) -> "疑似大唐", confirms when paired with complete no-SUL enquiry
        NetworkIdEngine eDtMin = new NetworkIdEngine();
        CellContext cDtMin = new CellContext("46000", null, null, 504990, 402);
        eDtMin.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  p0-nominal : -100\n  useFullResumeID : true\n"), cDtMin);
        assertEquals("疑似大唐", eDtMin.getResult(cDtMin).nrVendor);
        eDtMin.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  maxCarriersRequestedDL : 2\n  frequencyBandListFilter\n    bandNR : 41\n"), cDtMin);
        assertEquals("大唐", eDtMin.getResult(cDtMin).nrVendor);

        // useFullResumeID : true with Huawei supplementaryUplink -> 华为 (Datang suppressed by SUL)
        NetworkIdEngine eHwSul = new NetworkIdEngine();
        CellContext cHwSul = new CellContext("46000", null, null, 504990, 403);
        eHwSul.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  supplementaryUplink : {}\n  useFullResumeID : true\n"), cHwSul);
        assertEquals("华为", eHwSul.getResult(cHwSul).nrVendor);

        // Real Ericsson Unicom n78: p0-NominalWithGrant=-104, p0-nominal=-100, alpha=alpha1 -> 疑似爱立信
        NetworkIdEngine eEr104 = new NetworkIdEngine();
        CellContext cEr104 = new CellContext("46001", null, null, 627264, 404);
        eEr104.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  p0-NominalWithGrant : -104\n  p0-nominal : -100\n"), cEr104);
        eEr104.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "dl-dcch -> c1 -> rrcReconfiguration\n"
                        + " pusch-PowerControl\n  p0-AlphaSets\n   [0]\n    alpha : alpha1\n"), cEr104);
        ResultSnapshot sEr104 = eEr104.getResult(cEr104);
        assertEquals("疑似爱立信", sEr104.nrVendor);
        assertTrue(sEr104.nrEvidence.contains("PUSCH完全补偿路损(alpha1, p0=-104)"));

        // ZTE FDD: p0=-76/-104 + alpha1 -> 中兴 (Ericsson low-p0 bonus must NOT apply to ZTE p0 pairs)
        NetworkIdEngine eZte104 = new NetworkIdEngine();
        CellContext cZte104 = new CellContext("46001", null, null, 422000, 405);
        eZte104.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  p0-nominal : -76\n  p0-NominalWithGrant : -104\n"), cZte104);
        eZte104.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "dl-dcch -> c1 -> rrcReconfiguration\n"
                        + " pusch-PowerControl\n  p0-AlphaSets\n   [0]\n    alpha : alpha1\n"), cZte104);
        assertEquals("中兴", eZte104.getResult(cZte104).nrVendor);
    }

    // -----------------------------------------------------------------------
    // 13. Multi-RRCReconfiguration & Multi-BWP deduplication / integration
    // -----------------------------------------------------------------------

    @Test
    public void testMultiRrcReconfigAndMultiBwpIntegration() {
        NetworkIdEngine engine = new NetworkIdEngine();
        CellContext ctx = new CellContext("46001", null, null, 627264, 501);

        // RRCSetup brings bsr-Config + phr-Config (4 MAC items) + PUCCH set 0 (0..7)
        engine.ingest(SignalingParser.parse("DL_CCCH / RRCSetup",
                "rrcSetup\n"
                        + " masterCellGroup\n"
                        + "  mac-CellGroupConfig\n"
                        + "   bsr-Config\n"
                        + "    retxBSR-Timer : sf1280\n"
                        + "   phr-Config -> setup\n"
                        + "    phr-PeriodicTimer : sf100\n"
                        + "    phr-ProhibitTimer : sf50\n"
                        + "    phr-Tx-PowerFactorChange : dB3\n"
                        + "    phr-ModeOtherCG : real\n"
                        + "  spCellConfig\n"
                        + "   spCellConfigDedicated\n"
                        + "    uplinkConfig\n"
                        + "     initialUplinkBWP\n"
                        + "      pucch-Config -> setup\n"
                        + "       resourceSetToAddModList\n"
                        + "        [0]\n"
                        + "         pucch-ResourceSetId : 0\n"
                        + "         resourceList { 0, 1, 2, 3, 4, 5, 6, 7 }\n"), ctx, 5L);

        // RRCReconfiguration #1 (msgKey=10): adds sr-ProhibitTimer (5th/6th MAC item), partial ZP-CSI-RS, aperiodic CSI
        String reconfig1 = "dl-dcch -> c1 -> rrcReconfiguration\n"
                + " masterCellGroup\n"
                + "  mac-CellGroupConfig\n"
                + "   schedulingRequestConfig\n"
                + "    schedulingRequestToAddModList\n"
                + "     [0]\n"
                + "      sr-ProhibitTimer : ms16\n"
                + "  spCellConfig\n"
                + "   spCellConfigDedicated\n"
                + "    initialDownlinkBWP\n"
                + "     zp-CSI-RS-ResourceToAddModList\n"
                + "      [0]\n       zp-CSI-RS-ResourceId : 12\n"
                + "      [1]\n       zp-CSI-RS-ResourceId : 13\n"
                + "      [2]\n       zp-CSI-RS-ResourceId : 16\n"
                + "      [3]\n       zp-CSI-RS-ResourceId : 17\n"
                + "    csi-MeasConfig -> setup\n"
                + "     csi-ReportConfigToAddModList\n"
                + "      [0]\n"
                + "       reportConfigType -> aperiodic\n"
                + "       timeRestrictionForChannelMeasurements : notConfigured\n";
        engine.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration", reconfig1), ctx, 10L);

        // RRCReconfiguration #2 (msgKey=20): adds PUCCH set 1 (8..9), remaining ZP-CSI-RS, and alpha1 in second BWP
        engine.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "dl-dcch -> c1 -> rrcReconfiguration\n"
                        + " masterCellGroup\n"
                        + "  spCellConfig\n"
                        + "   spCellConfigDedicated\n"
                        + "    initialDownlinkBWP\n"
                        + "     zp-CSI-RS-ResourceToAddModList\n"
                        + "      [0]\n       zp-CSI-RS-ResourceId : 18\n"
                        + "      [1]\n       zp-CSI-RS-ResourceId : 19\n"
                        + "    uplinkConfig\n"
                        + "     initialUplinkBWP\n"
                        + "      pucch-Config -> setup\n"
                        + "       resourceSetToAddModList\n"
                        + "        [0]\n"
                        + "         pucch-ResourceSetId : 1\n"
                        + "         resourceList { 8, 9 }\n"
                        + "     uplinkBWP-ToAddModList\n"
                        + "      [0]\n"
                        + "       pusch-Config -> setup\n"
                        + "        pusch-PowerControl\n"
                        + "         p0-AlphaSets\n"
                        + "          [0]\n"
                        + "           alpha : alpha1\n"), ctx, 20L);

        // Duplicate RRCReconfiguration #1 (msgKey=10) must be deduplicated
        engine.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration", reconfig1), ctx, 10L);

        ResultSnapshot snap = engine.getResult(ctx);
        assertEquals("爱立信", snap.nrVendor);
        assertEquals(2, snap.nrReconfigCount);
        assertTrue(snap.nrEvidence.contains("MAC参数组合(ms16/sf1280/sf100/sf50/dB3/real)"));
        assertTrue(snap.nrEvidence.contains("PUCCH资源集(集0=0-7, 集1=8-9)"));
        assertTrue(snap.nrEvidence.contains("ZP-CSI-RS编号(12/13/16-23)"));
        assertTrue(snap.nrEvidence.contains("PUSCH完全补偿路损(alpha1)"));
        assertTrue(snap.nrEvidence.contains("仅非周期CSI且未开timeRestriction"));
        assertFalse(snap.nrEvidence.isEmpty());
        for (String line : snap.formatDetailLines("NR-SA")) {
            assertFalse(line.contains("RRC重配"));
        }

        // Empty nrEvidence with nrReconfigCount > 0 must not emit 5G识别依据： or RRC重配
        ResultSnapshot reconfigOnly = new ResultSnapshot(
                null, "华为", null, null, null, null, null, null, null, null);
        reconfigOnly.nrReconfigCount = 2;
        List<String> reconfigOnlyLines = reconfigOnly.formatDetailLines("NR-SA");
        assertFalse(reconfigOnlyLines.contains("5G识别依据："));
        for (String line : reconfigOnlyLines) {
            assertFalse(line.contains("RRC重配"));
        }

        // RRCReconfiguration #3 (msgKey=30) adds periodic CSI -> cancels aperiodic-only CSI bonus
        engine.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "dl-dcch -> c1 -> rrcReconfiguration\n"
                        + " csi-ReportConfigToAddModList\n"
                        + "  [0]\n"
                        + "   reportConfigType -> periodic\n"), ctx, 30L);
        ResultSnapshot snap3 = engine.getResult(ctx);
        assertEquals(3, snap3.nrReconfigCount);
        assertFalse(snap3.nrEvidence.contains("仅非周期CSI且未开timeRestriction"));

        // Split UECapabilityEnquiry (n1+n78 in msg1, n5+n8 in msg2) -> merged 疑似中兴
        NetworkIdEngine capEngine = new NetworkIdEngine();
        CellContext capCtx = new CellContext("46001", null, null, 627264, 502);
        capEngine.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  frequencyBandListFilter\n    bandNR : 1\n    bandNR : 78\n"), capCtx, 1L);
        assertNull(capEngine.getResult(capCtx).nrVendor);
        capEngine.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  frequencyBandListFilter\n    bandNR : 5\n    bandNR : 8\n"), capCtx, 2L);
        assertEquals("疑似中兴", capEngine.getResult(capCtx).nrVendor);
    }

    @Test
    public void testNrSignalingSufficiencyCheck() {
        // 1. Empty record
        NetworkIdEngine empty = new NetworkIdEngine();
        ResultSnapshot sEmpty = empty.getResult(new CellContext("46000", null, null, 504990, 600));
        assertFalse(sEmpty.hasSufficientNrSignaling("NR-SA"));
        assertFalse(sEmpty.hasSufficientNrSignaling("NR-NSA"));
        assertTrue(sEmpty.hasSufficientNrSignaling("LTE"));

        // 2. Only NR SIB1 (even strong Nokia p0=-110/-100) -> insufficient for NR-SA
        NetworkIdEngine sibOnly = new NetworkIdEngine();
        CellContext cSib = new CellContext("46000", null, null, 504990, 601);
        sibOnly.ingest(SignalingParser.parse("SIB1",
                "NR5G RRC OTA Packet\nservingCellConfigCommon\n  p0-nominal : -110\n  p0-NominalWithGrant : -100\n"), cSib);
        ResultSnapshot sSib = sibOnly.getResult(cSib);
        assertTrue(sSib.hasNrSib1);
        assertFalse(sSib.hasSufficientNrSignaling("NR-SA"));
        assertFalse(sSib.hasSufficientNrSignaling("NR-NSA"));

        // 3. Only RRCReconfiguration (even PCI+1008, no dedicatedSIB1-Delivery) -> insufficient for NR-SA, sufficient for NR-NSA
        NetworkIdEngine reconfigOnly = new NetworkIdEngine();
        CellContext cReconfig = new CellContext("46001", null, null, 627264, 11);
        reconfigOnly.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "dl-dcch -> c1 -> rrcReconfiguration\n  pdcch-DMRS-ScramblingID : 1019\n"), cReconfig);
        ResultSnapshot sReconfig = reconfigOnly.getResult(cReconfig);
        assertFalse(sReconfig.hasNrSib1);
        assertFalse(sReconfig.hasSufficientNrSignaling("NR-SA"));
        assertTrue(sReconfig.hasSufficientNrSignaling("NR-NSA"));

        // 4. Only UECapabilityEnquiry -> insufficient for NR-SA, sufficient for NR-NSA
        NetworkIdEngine capOnly = new NetworkIdEngine();
        CellContext cCap = new CellContext("46000", null, null, 504990, 602);
        capOnly.ingest(SignalingParser.parse("UECapabilityEnquiry",
                "ueCapabilityEnquiry\n  maxCarriersRequestedDL : 4\n  frequencyBandListFilter\n    bandNR : 80\n"), cCap);
        ResultSnapshot sCap = capOnly.getResult(cCap);
        assertFalse(sCap.hasSufficientNrSignaling("NR-SA"));
        assertTrue(sCap.hasSufficientNrSignaling("NR-NSA"));

        // 5. Only RRCSetup -> insufficient for NR-SA
        NetworkIdEngine setupOnly = new NetworkIdEngine();
        CellContext cSetup = new CellContext("46000", null, null, 504990, 603);
        setupOnly.ingest(SignalingParser.parse("RRCSetup",
                "rrcSetup\n  masterCellGroup\n    pucch-PowerControl\n      deltaF-PUCCH-f2 : 1\n      deltaF-PUCCH-f3 : 3\n"), cSetup);
        assertFalse(setupOnly.getResult(cSetup).hasSufficientNrSignaling("NR-SA"));

        // 6. SIB1 + RRCSetup / RRCResume / UECapabilityEnquiry / RRCReconfiguration -> sufficient for NR-SA
        String sib1 = "NR5G RRC OTA Packet\nservingCellConfigCommon\n  p0-NominalWithGrant : -74\n";
        String[][] dedicatedMsgs = {
                {"RRCSetup", "rrcSetup\n  masterCellGroup\n    rlc-BearerToAddModList\n"},
                {"RRCResume", "rrcResume\n  masterCellGroup\n    pucch-PowerControl\n      deltaF-PUCCH-f2 : 1\n      deltaF-PUCCH-f3 : 3\n"},
                {"UECapabilityEnquiry", "ueCapabilityEnquiry\n  maxCarriersRequestedDL : 4\n  frequencyBandListFilter\n    bandNR : 80\n"},
                {"DL_DCCH / RRCReconfiguration", "dl-dcch -> c1 -> rrcReconfiguration\n  pdcch-DMRS-ScramblingID : 1618\n"}
        };
        for (int i = 0; i < dedicatedMsgs.length; i++) {
            NetworkIdEngine e = new NetworkIdEngine();
            CellContext c = new CellContext("46000", null, null, 504990, 610 + i);
            e.ingest(SignalingParser.parse("SIB1", sib1), c);
            e.ingest(SignalingParser.parse(dedicatedMsgs[i][0], dedicatedMsgs[i][1]), c);
            assertTrue("Case " + dedicatedMsgs[i][0] + " should be sufficient",
                    e.getResult(c).hasSufficientNrSignaling("NR-SA"));
        }

        // 7. RRCReconfiguration containing dedicatedSIB1-Delivery -> both SIB1 and Reconfig satisfied
        NetworkIdEngine dedSib = new NetworkIdEngine();
        CellContext cDed = new CellContext("46000", null, null, 504990, 620);
        dedSib.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "NR5G RRC OTA Packet\ndl-dcch -> c1 -> rrcReconfiguration\n"
                        + "  dedicatedSIB1-Delivery\n"
                        + "    servingCellConfigCommon\n      p0-NominalWithGrant : -74\n"), cDed);
        ResultSnapshot sDed = dedSib.getResult(cDed);
        assertTrue(sDed.hasNrSib1);
        assertTrue(sDed.hasSufficientNrSignaling("NR-SA"));
    }

    @Test
    public void testTruncatedSignalingRejectionAndStrictRrcSetup() {
        // 1. Explicit decode error, purchase banner, truncation markers, unbalanced delimiters, dangling endings
        assertTrue(SignalingParser.isTruncatedBody("NR5G RRC OTA Packet\nASN.1 PER decode length failed.\n"));
        assertTrue(SignalingParser.isTruncatedBody("bcch-dl-sch -> c1 -> systemInformationBlockType1\n****************\n本功能不免费或者受限\n"));
        assertTrue(SignalingParser.isTruncatedBody("rrcSetup\n  masterCellGroup\n    [truncated]\n"));
        assertTrue(SignalingParser.isTruncatedBody("rrcSetup\n  masterCellGroup\n  ...\n"));
        assertTrue(SignalingParser.isTruncatedBody("rrcSetup {\n  masterCellGroup {\n    pucch-PowerControl\n}"));
        assertTrue(SignalingParser.isTruncatedBody("rrcSetup\n  masterCellGroup\n    [0\n"));
        assertTrue(SignalingParser.isTruncatedBody("rrcSetup\n  masterCellGroup (\n"));
        assertTrue(SignalingParser.isTruncatedBody("dl-dcch -> c1 ->\n"));
        assertTrue(SignalingParser.isTruncatedBody("servingCellConfigCommon\n  p0-nominal :\n"));
        assertTrue(SignalingParser.isTruncatedBody("servingCellConfigCommon\n  p0-nominal =\n"));
        assertTrue(SignalingParser.isTruncatedBody("dl-dcch -> c1 -> rrcReconfiguration\n  resourceList { 0, 1 }\n  mcc"));
        assertTrue(SignalingParser.isTruncatedBody("bcch-dl-sch -> c1 -> systemInformationBlockType1\n  [0]\n"));

        // Valid ASN.1 identifiers containing "truncated" must NOT be flagged
        assertFalse(SignalingParser.isTruncatedBody(
                "rrcResume\n  truncatedResumeID-r13 : '1010'B\n  truncated5G-S-TMSI-r16 : '0101'B\n  ShortTruncatedBSR : 0\n"));

        // 2. Truncated NR packet produces no vendor/sufficiency signals and sets hasTruncatedNrSignaling
        ParsedSignaling truncSetup = SignalingParser.parse("DL_CCCH / RRCSetup",
                "NR5G RRC OTA Packet\n Physical Cell Id : 11\n"
                        + "dl-ccch -> c1 -> rrcSetup\n"
                        + "  masterCellGroup\n"
                        + "    spCellConfig\n"
                        + "      spCellConfigDedicated\n"
                        + "        uplinkConfig ->\n");
        assertTrue(truncSetup.isTruncated);
        assertFalse(truncSetup.hasAnySignal());
        assertFalse(truncSetup.rrcSetupMissingPucchPowerControl);

        NetworkIdEngine engine = new NetworkIdEngine();
        CellContext ctx = new CellContext("46000", null, null, 504990, 11);
        engine.ingest(truncSetup, ctx, 10L);
        ResultSnapshot snap = engine.getResult(ctx);
        assertTrue(snap.hasTruncatedNrSignaling);
        assertNull(snap.nrVendor);
        assertFalse(snap.hasNrSib1);
        assertFalse(snap.hasNrAttachSignal);
        assertFalse(snap.hasSufficientNrSignaling("NR-SA"));

        // 3. Partial RRCSetup (only radioBearerConfig / rlc-BearerToAddModList) must NOT trigger missing-PUCCH Ericsson +3
        ParsedSignaling earlyRrcSetup = SignalingParser.parse("RRCSetup",
                "rrcSetup\n"
                        + "  radioBearerConfig\n"
                        + "    srb-ToAddModList\n"
                        + "      srb-Identity : 1\n"
                        + "  masterCellGroup\n"
                        + "    rlc-BearerToAddModList\n"
                        + "      logicalChannelIdentity : 1\n");
        assertFalse(earlyRrcSetup.isTruncated);
        assertFalse(earlyRrcSetup.rrcSetupMissingPucchPowerControl);

        // 4. One truncated packet must NOT poison an existing complete cell
        NetworkIdEngine validEngine = new NetworkIdEngine();
        CellContext validCtx = new CellContext("46000", null, null, 504990, 22);
        validEngine.ingest(SignalingParser.parse("SIB1",
                "NR5G RRC OTA Packet\nservingCellConfigCommon\n  p0-NominalWithGrant : -74\n"), validCtx, 20L);
        validEngine.ingest(SignalingParser.parse("RRCSetup",
                "rrcSetup\n  masterCellGroup\n    pucch-PowerControl\n      deltaF-PUCCH-f2 : 1\n      deltaF-PUCCH-f3 : 3\n"), validCtx, 21L);
        validEngine.ingest(truncSetup, validCtx, 22L);
        ResultSnapshot validSnap = validEngine.getResult(validCtx);
        assertTrue(validSnap.hasSufficientNrSignaling("NR-SA"));
        assertEquals("华为", validSnap.nrVendor);
        assertTrue(validSnap.hasTruncatedNrSignaling);
    }

    @Test
    public void testCompactSummaryNetworkCapabilitiesOptional() {
        ResultSnapshot none = new ResultSnapshot(
                "华为", "华为", "8:2", "4波束", "支持", null, null, null, null, null);
        String sNone = none.formatCompactSummary("NR-SA");
        assertEquals("设备方:华为  tdd配比:8:2", sNone);
        assertFalse(sNone.contains("1024QAM"));
        assertFalse(sNone.contains("高铁"));
        assertFalse(sNone.contains("DSS"));

        ResultSnapshot confirmed = new ResultSnapshot(
                "华为", "华为", "8:2", null, null, "支持", "是", "是", null, null);
        String sConfirmed = confirmed.formatCompactSummary("NR-SA");
        assertEquals("设备方:华为  tdd配比:8:2  1024QAM  高铁专网  DSS", sConfirmed);
        assertEquals("设备方:华为", confirmed.formatCompactSummary("LTE"));

        ResultSnapshot suspected = new ResultSnapshot(
                null, "中兴", null, null, null, null, "疑似", "疑似", null, null);
        assertEquals("设备方:中兴  疑似高铁专网  疑似DSS", suspected.formatCompactSummary("NR-SA"));
    }
}
