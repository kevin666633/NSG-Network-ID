package com.nsgmod.networkid;

import com.nsgmod.networkid.HostBindingsTest.*;
import com.nsgmod.networkid.NetworkIdEngine.CellContext;
import com.nsgmod.networkid.NetworkIdEngine.ResultSnapshot;
import com.nsgmod.networkid.SampleExporter.ExportSample;
import com.nsgmod.networkid.SignalingModels.ConfidenceLevel;

import java.util.List;

/**
 * Pure-probe verification for NSG Network ID 1.3.0 via app_process on Android 14 emulator.
 * All production classes load exclusively from the target APK on CLASSPATH.
 */
public final class Probe130Lifecycle {
    private static final String TITLE = "Common::Message::Message_Title";
    private static final String RECONFIG = "DL_DCCH / RRCReconfiguration";
    private static final String HEAD = "NR5G RRC OTA Packet\n Physical Cell Id : 11\n Frequency : 504990\n";
    private static final String RRC = HEAD + "dl-dcch -> c1 -> rrcReconfiguration\n masterCellGroup\n";
    private static final String ER = RRC + "  spCellConfig\n   spCellConfigDedicated\n    initialDownlinkBWP\n"
            + "     pdcch-Config -> setup\n      pdcch-DMRS-ScramblingID : 1019\n";
    private static final String ZTE = RRC + "  spCellConfig\n   spCellConfigDedicated\n    pucch-PowerControl\n"
            + "     deltaF-PUCCH-f0 : 0\n     deltaF-PUCCH-f1 : -3\n     deltaF-PUCCH-f2 : 6\n"
            + "     deltaF-PUCCH-f3 : 0\n     deltaF-PUCCH-f4 : 0\n";
    private static final CellContext C = new CellContext("46000", null, null, 504990, 11);

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static String bin(int id) {
        return String.format("%36s", Integer.toBinaryString(id)).replace(' ', '0');
    }

    private static String sib(int id, String extra) {
        return HEAD + " Pdu Number : BCCH_DL_SCH\nbcch-dl-sch -> c1 -> systemInformationBlockType1\n"
                + " cellAccessRelatedInfo\n  plmn-IdentityInfoList\n   [0]\n    plmn-IdentityList\n     [0]\n"
                + "      mcc : 460\n      mnc : 00\n    cellIdentity : '" + bin(id) + "'B\n"
                + " servingCellConfigCommon\n  p0-nominal : -100\n" + extra;
    }

    private static String cap(String body) {
        return HEAD + "dl-dcch -> c1 -> ueCapabilityEnquiry\n ue-CapabilityRAT-RequestList\n  [0]\n"
                + "   rat-Type : nr\n   capabilityRequestFilter\n" + body;
    }

    private static CellContext ctxWithId(String id) {
        return new CellContext("46000", null, null, 504990, 11, null, id);
    }

    public static void main(String[] args) throws Exception {
        System.out.println("probe130_lifecycle_source=" + NetworkIdEngine.class.getClassLoader());
        System.out.println("rule_version=" + VendorRules.RULE_VERSION);

        // 1. 3.1 A->B->A return + no-CellID reconfig attributed to A (not B)
        HostBindings host = new HostBindings(Header.class, DataSource.class, Property.class, Property.Iterator.class);
        DataSource aba = new DataSource();
        aba.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 100, 504990);
        aba.add(0, "NR5G::Serving_Cell::NR_PCI", 100, 11);
        aba.add(0, "NR5G::Serving_Cell::NR_CellID", 100, 1L);
        aba.add(0, "NR5G::Serving_Cell::NR_CellID", 200, 2L);
        aba.add(0, "NR5G::Serving_Cell::NR_CellID", 300, 1L);
        aba.add(0, TITLE, 101, "SIB1"); aba.details.put(101L, sib(1, ""));
        aba.add(0, TITLE, 201, "SIB1"); aba.details.put(201L, sib(2, ""));
        aba.add(0, TITLE, 301, RECONFIG); aba.details.put(301L, ER);
        CellReader rAba = new CellReader(host, aba, 0, 310);
        NetworkScanner scanAba = new NetworkScanner(host);
        scanAba.update(rAba, "NR-SA", 1000L);
        for (int i = 0; i < 4; i++) scanAba.scan(rAba, 1000L + i * 500L, true, () -> true);
        String abaA = scanAba.result().nrVendor;
        String abaB = scanAba.engine().getResult(ctxWithId("2")).nrVendor;
        check("爱立信".equals(abaA) && abaB == null, "A->B->A failed: A=" + abaA + " B=" + abaB);
        System.out.println("PASS_3_1_ABA=A:" + abaA + ",B:" + abaB);

        // 2. 3.1 Repeated A->B->A->B out-of-order ingestion
        NetworkIdEngine eAbab = new NetworkIdEngine();
        eAbab.ingest(SignalingParser.parse("SIB1", sib(2, "")), C, 400L);
        eAbab.ingest(SignalingParser.parse("SIB1", sib(1, "")), C, 300L);
        eAbab.ingest(SignalingParser.parse(RECONFIG, ER), C, 210L);
        eAbab.ingest(SignalingParser.parse("SIB1", sib(2, "")), C, 200L);
        eAbab.ingest(SignalingParser.parse(RECONFIG, ZTE), C, 110L);
        eAbab.ingest(SignalingParser.parse("SIB1", sib(1, "")), C, 100L);
        check("中兴".equals(eAbab.getResult(ctxWithId("1")).nrVendor)
                && "爱立信".equals(eAbab.getResult(ctxWithId("2")).nrVendor), "Out-of-order A->B->A->B failed");
        System.out.println("PASS_3_1_ABAB_OOO=A:中兴,B:爱立信");

        // 3. 3.2 Separate MFBI n41 + n90 must NOT confirm Ericsson; same-message MFBI DOES confirm (6pt strong)
        NetworkIdEngine eMfbiSplit = new NetworkIdEngine();
        eMfbiSplit.ingest(SignalingParser.parse("UECapabilityEnquiry", cap("    frequencyBandListFilter\n     [0]\n      bandNR : 41\n")), C, 100L);
        eMfbiSplit.ingest(SignalingParser.parse("UECapabilityEnquiry", cap("    frequencyBandListFilter\n     [0]\n      bandNR : 90\n")), C, 200L);
        check(eMfbiSplit.getResult(C).nrVendor == null, "Split MFBI should be null");
        NetworkIdEngine eMfbiSame = new NetworkIdEngine();
        eMfbiSame.ingest(SignalingParser.parse("UECapabilityEnquiry", cap("    frequencyBandListFilter\n     [0]\n      bandNR : 41\n     [1]\n      bandNR : 90\n")), C, 100L);
        check("爱立信".equals(eMfbiSame.getResult(C).nrVendor)
                && eMfbiSame.getResult(C).confidenceLevel == ConfidenceLevel.CONFIRMED, "Same-msg MFBI must confirm");
        System.out.println("PASS_3_2_MFBI=split:null,same:爱立信");

        // 4. 3.2 Separate Huawei maxCarriers + SUL must NOT stitch; same-message DOES confirm (6pt strong)
        NetworkIdEngine eHwSplit = new NetworkIdEngine();
        eHwSplit.ingest(SignalingParser.parse("UECapabilityEnquiry", cap("    maxCarriersRequestedDL : 4\n    frequencyBandListFilter\n     [0]\n      bandNR : 78\n")), C, 100L);
        eHwSplit.ingest(SignalingParser.parse("UECapabilityEnquiry", cap("    frequencyBandListFilter\n     [0]\n      bandNR : 80\n")), C, 200L);
        check(!"华为".equals(eHwSplit.getResult(C).nrVendor), "Split maxCarriers+SUL must not confirm Huawei");
        NetworkIdEngine eHwSame = new NetworkIdEngine();
        eHwSame.ingest(SignalingParser.parse("UECapabilityEnquiry", cap("    maxCarriersRequestedDL : 4\n    frequencyBandListFilter\n     [0]\n      bandNR : 78\n     [1]\n      bandNR : 80\n")), C, 100L);
        check("华为".equals(eHwSame.getResult(C).nrVendor), "Same-msg maxCarriers+SUL must confirm Huawei");
        System.out.println("PASS_3_2_HW_SUL=split:null,same:华为");

        // 5. 3.3 Expired cache + ordinary SIB1 must NOT revive Ericsson
        long[] now = {1_000_000L};
        NetworkIdEngine eTtl = new NetworkIdEngine();
        eTtl.setSessionMeta("实时扫描", NetworkIdEngine.DEFAULT_CACHE_TTL_MS, () -> now[0]);
        eTtl.ingest(SignalingParser.parse("SIB1", sib(1, "")), C, 100L);
        eTtl.ingest(SignalingParser.parse(RECONFIG, ER), C, 110L);
        check("爱立信".equals(eTtl.getResult(C).nrVendor), "Initial Ericsson expected");
        now[0] += NetworkIdEngine.DEFAULT_CACHE_TTL_MS + 1_000L;
        check(eTtl.getResult(C).nrVendor == null, "Expired Ericsson must be null");
        now[0] += 1_000L;
        eTtl.ingest(SignalingParser.parse("SIB1", sib(1, "")), C, 500L);
        check(eTtl.getResult(C).nrVendor == null, "Ordinary SIB1 must not revive expired Ericsson");
        System.out.println("PASS_3_3_TTL=expired->sib1->null");

        // 6. 3.4 SIB1 SUL alone confirms Huawei (5pt strong), complete update revokes, truncated keeps
        NetworkIdEngine eSul = new NetworkIdEngine();
        String sulN80 = "  supplementaryUplink\n   frequencyInfoUL\n    frequencyBandList\n     [0]\n      freqBandIndicatorNR : 80\n";
        eSul.ingest(SignalingParser.parse("SIB1", sib(1, sulN80)), C, 100L);
        ResultSnapshot sSul1 = eSul.getResult(C);
        check("华为".equals(sSul1.nrVendor) && "已配置（n80）".equals(sSul1.sulDetail), "SIB1 SUL failed: " + sSul1.nrVendor + "/" + sSul1.sulDetail);
        eSul.ingest(SignalingParser.parse("SIB1", HEAD + "bcch-dl-sch -> c1 -> systemInformationBlockType1\n cellAccessRelatedInfo\n  cellIdentity :"), C, 150L);
        check("华为".equals(eSul.getResult(C).nrVendor), "Truncated SIB1 must not revoke SUL");
        eSul.ingest(SignalingParser.parse("SIB1", sib(1, "")), C, 200L);
        check(eSul.getResult(C).nrVendor == null && "未配置".equals(eSul.getResult(C).sulDetail), "Complete SIB1 update must revoke SUL");
        System.out.println("PASS_3_4_SIB1_SUL=confirm(n80)->trunc_kept->revoked");

        // 7. 3.5 Known Cell ID mismatch never falls back
        NetworkIdEngine eCid = new NetworkIdEngine();
        eCid.ingest(SignalingParser.parse("SIB1", sib(1, "")), C, 100L);
        eCid.ingest(SignalingParser.parse(RECONFIG, ER), C, 110L);
        check("爱立信".equals(eCid.getResult(ctxWithId("1")).nrVendor)
                && "爱立信".equals(eCid.getResult(ctxWithId("0x1")).nrVendor)
                && eCid.getResult(ctxWithId("2")).nrVendor == null, "Strict Cell ID matching failed");
        System.out.println("PASS_3_5_CELLID_STRICT=id1:爱立信,id2:null");

        // 8. 4.1 Hidden vendor consistency + 4.2 Frozen export snapshot + Compact UI layout
        NetworkIdEngine eUi = new NetworkIdEngine();
        eUi.setRatHint("NR-SA");
        eUi.ingest(SignalingParser.parse("SIB1", sib(1, sulN80 + "  ssb-PositionsInBurst\n   inOneGroup : '11111111'B\n"
                + "  redCap-ConfigCommon-r17\n  cellBarredRedCap1Rx-r17 : notBarred\n  cellBarredRedCap2Rx-r17 : notBarred\n")), C, 100L);
        ResultSnapshot rUi = eUi.getResult(C);
        List<String> compact = rUi.formatDetailLines("NR-SA");
        check(compact.contains("5G设备商：华为")
                && compact.contains("SSB波束：8（广播）")
                && compact.contains("RedCap：1Rx、2Rx")
                && compact.contains("SUL：已配置（n80）")
                && compact.contains(" · SIB1配置了SUL（+5）"), "Compact detail lines mismatch: " + compact);
        String hiddenAll = String.join("\n", rUi.formatDetailLines("NR-SA", true, "采集中", null, "(6s后确认)"))
                + "\n" + String.join("\n", rUi.formatAdvancedLines("NR-SA", true, "采集中"))
                + "\n" + rUi.formatCompactSummary("NR-SA", true, "采集中");
        check(!hiddenAll.contains("华为") && hiddenAll.contains("5G设备商：采集中（6s）"), "Hidden vendor leaked!");

        SampleExporter.Snapshot frozen = SampleExporter.freeze(rUi, C, "NR-SA", "1.3.0", false, 800L, 47);
        String beforeJson = frozen.build("").toJson();
        eUi.ingest(SignalingParser.parse("SIB1", sib(1, "")), C, 200L);
        ExportSample afterExport = frozen.build("现网复测");
        check("华为".equals(afterExport.nrVendor)
                && beforeJson.replace("\"userLabel\": \"\"", "").equals(afterExport.toJson().replace("\"userLabel\": \"现网复测\"", "")),
                "Frozen export mutated!");
        System.out.println("PASS_4_1_AND_4_2_AND_UI=OK");
    }
}
