package com.nsgmod.networkid;

import com.nsgmod.networkid.HostBindingsTest.*;
import com.nsgmod.networkid.NetworkIdEngine.CellContext;
import com.nsgmod.networkid.NetworkIdEngine.ResultSnapshot;
import com.nsgmod.networkid.NetworkHistoryStore.ModeFilter;
import com.nsgmod.networkid.SampleExporter.ExportSample;
import com.nsgmod.networkid.SignalingModels.ConfidenceLevel;

/**
 * Extended probe for NSG Network ID 1.3.0 verification via app_process.
 * Compiled separately without product classes; all engine classes load from the APK.
 */
public final class Probe130 {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) throws Exception {
        System.out.println("probe130_source=" + NetworkIdEngine.class.getClassLoader());
        System.out.println("rule_version=" + VendorRules.RULE_VERSION);

        // 1. Samsung FR1 vs FR2 + independent scoring + no p0 zeroing
        NetworkIdEngine e = new NetworkIdEngine();
        CellContext fr1Ctx = new CellContext("46000", null, null, 504990, 11);
        String samFr1 = "NR5G RRC OTA Packet\n Physical Cell Id : 11\n Frequency : 504990\n"
                + "dl-dcch -> c1 -> rrcReconfiguration\n masterCellGroup\n  spCellConfig\n   spCellConfigDedicated\n"
                + "    uplinkConfig\n     initialUplinkBWP\n      pucch-Config -> setup\n       pucch-PowerControl\n"
                + "        deltaF-PUCCH-f0 : 7\n        deltaF-PUCCH-f1 : 3\n"
                + "        deltaF-PUCCH-f2 : 1\n        deltaF-PUCCH-f3 : 9\n";
        e.ingest(SignalingParser.parse("RRCReconfiguration", samFr1), fr1Ctx, 100L);
        ResultSnapshot rFr1 = e.getResult(fr1Ctx);
        check("三星".equals(rFr1.nrVendor), "FR1 Samsung expected: " + rFr1.nrVendor);
        System.out.println("PASS_FR1_SAMSUNG=" + rFr1.nrVendor + " " + rFr1.nrEvidence);

        // 2. Samsung FR2 mmWave 0/0/0/9 accepted on FR2 ARFCN 2070000
        NetworkIdEngine eFr2 = new NetworkIdEngine();
        CellContext fr2Ctx = new CellContext("46000", null, null, 2070000, 11);
        String samFr2 = "NR5G RRC OTA Packet\n Physical Cell Id : 11\n Frequency : 2070000\n"
                + "dl-dcch -> c1 -> rrcReconfiguration\n masterCellGroup\n  spCellConfig\n   spCellConfigDedicated\n"
                + "    uplinkConfig\n     initialUplinkBWP\n      pucch-Config -> setup\n       pucch-PowerControl\n"
                + "        deltaF-PUCCH-f0 : 0\n        deltaF-PUCCH-f1 : 0\n"
                + "        deltaF-PUCCH-f2 : 0\n        deltaF-PUCCH-f3 : 9\n";
        eFr2.ingest(SignalingParser.parse("RRCReconfiguration", samFr2), fr2Ctx, 100L);
        ResultSnapshot rFr2 = eFr2.getResult(fr2Ctx);
        check("三星".equals(rFr2.nrVendor), "FR2 Samsung expected: " + rFr2.nrVendor);
        System.out.println("PASS_FR2_SAMSUNG=" + rFr2.nrVendor + " " + rFr2.nrEvidence);

        // 3. ZTE NZP-CSI-RS resourceId >= 36 + scrambling = PCI + id (2 -> 疑似中兴, 3 -> 中兴, released -> null)
        NetworkIdEngine eZte = new NetworkIdEngine();
        CellContext zteCtx = new CellContext("46001", null, null, 627264, 100);
        String nzp2 = "NR5G RRC OTA Packet\n Physical Cell Id : 100\n Frequency : 627264\n"
                + "dl-dcch -> c1 -> rrcReconfiguration\n masterCellGroup\n  spCellConfig\n   spCellConfigDedicated\n"
                + "    initialDownlinkBWP\n     pdsch-Config -> setup\n      csi-MeasConfig -> setup\n"
                + "       nzp-CSI-RS-ResourceToAddModList\n"
                + "        [0]\n         nzp-CSI-RS-ResourceId : 36\n         scramblingID : 136\n"
                + "        [1]\n         nzp-CSI-RS-ResourceId : 37\n         scramblingID : 137\n";
        eZte.ingest(SignalingParser.parse("RRCReconfiguration", nzp2), zteCtx, 100L);
        ResultSnapshot rZteSus = eZte.getResult(zteCtx);
        check("疑似中兴".equals(rZteSus.nrVendor), "2x NZP-CSI-RS expected 疑似中兴: " + rZteSus.nrVendor);
        String nzp3 = "NR5G RRC OTA Packet\n Physical Cell Id : 100\n Frequency : 627264\n"
                + "dl-dcch -> c1 -> rrcReconfiguration\n masterCellGroup\n  spCellConfig\n   spCellConfigDedicated\n"
                + "    initialDownlinkBWP\n     pdsch-Config -> setup\n      csi-MeasConfig -> setup\n"
                + "       nzp-CSI-RS-ResourceToAddModList\n"
                + "        [0]\n         nzp-CSI-RS-ResourceId : 38\n         scramblingID : 138\n";
        eZte.ingest(SignalingParser.parse("RRCReconfiguration", nzp3), zteCtx, 110L);
        ResultSnapshot rZte = eZte.getResult(zteCtx);
        check("中兴".equals(rZte.nrVendor), "3x NZP-CSI-RS expected 中兴: " + rZte.nrVendor);
        String nzpRel = "NR5G RRC OTA Packet\n Physical Cell Id : 100\n Frequency : 627264\n"
                + "dl-dcch -> c1 -> rrcReconfiguration\n masterCellGroup\n  spCellConfig\n   spCellConfigDedicated\n"
                + "    initialDownlinkBWP\n     pdsch-Config -> setup\n      csi-MeasConfig -> setup\n"
                + "       nzp-CSI-RS-ResourceToReleaseList\n        [0] : 36\n        [1] : 37\n        [2] : 38\n";
        eZte.ingest(SignalingParser.parse("RRCReconfiguration", nzpRel), zteCtx, 120L);
        check(eZte.getResult(zteCtx).nrVendor == null, "Released NZP-CSI-RS must clear vendor");
        System.out.println("PASS_ZTE_NZP=" + rZteSus.nrVendor + "->" + rZte.nrVendor + "->null " + rZte.nrEvidence);

        // 4. Ericsson SCG servCellIndex=7 + SCell PCI+1008 aux + SCell DSS release + index reuse
        NetworkIdEngine eEr = new NetworkIdEngine();
        CellContext erCtx = new CellContext("46001", null, null, 627264, 50);
        String scgAdd = "NR5G RRC OTA Packet\n Physical Cell Id : 50\n Frequency : 627264\n"
                + "dl-dcch -> c1 -> rrcReconfiguration\n secondaryCellGroup\n"
                + "  spCellConfig\n   servCellIndex : 7\n"
                + "  sCellToAddModList\n   [0]\n    sCellIndex : 1\n    sCellConfigCommon\n     physCellId : 252\n"
                + "    sCellConfigDedicated\n     lte-CRS-ToMatchAround -> setup\n"
                + "     initialDownlinkBWP\n      pdcch-Config -> setup\n       pdcch-DMRS-ScramblingID : 1260\n";
        eEr.ingest(SignalingParser.parse("RRCReconfiguration", scgAdd), erCtx, 100L);
        ResultSnapshot rEr1 = eEr.getResult(erCtx);
        check("爱立信".equals(rEr1.nrVendor), "Ericsson SCG+SCell expected: " + rEr1.nrVendor);
        check("SCell(252)".equals(rEr1.scellDss), "SCell(252) DSS expected: " + rEr1.scellDss);

        // Index reuse on same sCellIndex 1 with PCI 300 must wipe 252 features
        String reuse = "NR5G RRC OTA Packet\n Physical Cell Id : 50\n Frequency : 627264\n"
                + "dl-dcch -> c1 -> rrcReconfiguration\n secondaryCellGroup\n"
                + "  sCellToAddModList\n   [0]\n    sCellIndex : 1\n    sCellConfigCommon\n     physCellId : 300\n"
                + "    sCellConfigDedicated\n     tag-Id : 1\n";
        eEr.ingest(SignalingParser.parse("RRCReconfiguration", reuse), erCtx, 110L);
        ResultSnapshot rEr2 = eEr.getResult(erCtx);
        check(rEr2.scellDss == null, "Reused index must wipe SCell(252) DSS: " + rEr2.scellDss);
        System.out.println("PASS_SCG_SCELL_REUSE=" + rEr2.nrVendor + " scellDss=" + rEr2.scellDss);

        // 5. Nokia Beta + SR 8 + confidence check
        NetworkIdEngine eNk = new NetworkIdEngine();
        CellContext nkCtx = new CellContext("46011", null, null, 627264, 77);
        String nkRec = "NR5G RRC OTA Packet\n Physical Cell Id : 77\n Frequency : 627264\n"
                + "dl-dcch -> c1 -> rrcReconfiguration\n masterCellGroup\n  spCellConfig\n   spCellConfigDedicated\n"
                + "    uplinkConfig\n     initialUplinkBWP\n"
                + "      pucch-Config -> setup\n       schedulingRequestResourceToAddModList\n        [0]\n         schedulingRequestResourceId : 8\n"
                + "      pusch-Config -> setup\n       uci-OnPUSCH -> setup\n        betaOffsets -> semiStatic\n"
                + "         betaOffsetACK-Index1 : 11\n         betaOffsetACK-Index2 : 4\n         betaOffsetACK-Index3 : 6\n"
                + "         betaOffsetCSI-Part1-Index1 : 13\n         betaOffsetCSI-Part1-Index2 : 13\n"
                + "         betaOffsetCSI-Part2-Index1 : 13\n         betaOffsetCSI-Part2-Index2 : 13\n";
        eNk.ingest(SignalingParser.parse("RRCReconfiguration", nkRec), nkCtx, 100L);
        ResultSnapshot rNk = eNk.getResult(nkCtx);
        check("诺基亚".equals(rNk.nrVendor) && rNk.confidenceLevel == ConfidenceLevel.CONFIRMED,
                "Nokia Beta+SR8 expected CONFIRMED: " + rNk.nrVendor + "/" + rNk.confidenceLevel);
        System.out.println("PASS_NOKIA=" + rNk.nrVendor + " conf=" + rNk.confidenceLevel);

        // 6. Sanitized export & round-trip reproduction + history store isolation
        ExportSample sample = SampleExporter.buildSample(
                rNk, nkCtx, "NR-SA", "1.3.0", false, 1200L, "IMSI=460001234567890 测试", 123);
        String json = sample.toJson();
        check(!json.contains("460001234567890"), "IMSI leaked in export json!");
        ExportSample reloaded = SampleExporter.fromJson(json);
        check("诺基亚".equals(SampleExporter.reEvaluate(reloaded).resolvedVendor), "Round-trip eval mismatch");

        NetworkHistoryStore hist = new NetworkHistoryStore();
        hist.record(rNk, nkCtx, "NR-SA", false, 1_700_000_000_000L);
        check(hist.list(ModeFilter.LIVE, 1_700_000_001_000L).size() == 1, "History size mismatch");
        System.out.println("PASS_EXPORT_HISTORY=OK");
        if (args != null && args.length > 0 && "--dump-sample-json".equals(args[0])) {
            System.out.println("SAMPLE_JSON_BEGIN");
            System.out.println(json);
            System.out.println("SAMPLE_JSON_END");
        }
    }
}
