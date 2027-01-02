package com.nsgmod.networkid;

import com.nsgmod.networkid.HostBindingsTest.*;
import com.nsgmod.networkid.NetworkIdEngine.CellContext;
import com.nsgmod.networkid.NetworkIdEngine.ResultSnapshot;
import com.nsgmod.networkid.SampleExporter.ExportSample;
import com.nsgmod.networkid.SignalingModels.ConfidenceLevel;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

/**
 * 1.3.0 regression suite. Every case reproduces a defect observed in pre-release 1.3.0 with synthetic NSG-style
 * decoded text (negative case) and pins the still-valid behaviour (positive control).
 */
public class Lifecycle130Test {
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

    private static String bin(int id) {
        return String.format("%36s", Integer.toBinaryString(id)).replace(' ', '0');
    }

    /** Complete NR SIB1 (cellAccessRelatedInfo + servingCellConfigCommon). */
    private static String sib(int id, String commonExtra) {
        return HEAD + " Pdu Number : BCCH_DL_SCH\nbcch-dl-sch -> c1 -> systemInformationBlockType1\n"
                + " cellAccessRelatedInfo\n  plmn-IdentityInfoList\n   [0]\n    plmn-IdentityList\n     [0]\n"
                + "      mcc : 460\n      mnc : 00\n    cellIdentity : '" + bin(id) + "'B\n"
                + " servingCellConfigCommon\n  p0-nominal : -100\n" + commonExtra;
    }

    private static String sib(int id) {
        return sib(id, "");
    }

    private static String cap(String body) {
        return "NR5G RRC OTA Packet\n Physical Cell Id : 11\n Frequency : 504990\n"
                + "dl-dcch -> c1 -> ueCapabilityEnquiry\n ue-CapabilityRAT-RequestList\n  [0]\n   rat-Type : nr\n"
                + "   capabilityRequestFilter\n" + body;
    }

    private static CellContext ctxWithId(String id) {
        return new CellContext("46000", null, null, 504990, 11, null, id);
    }

    private static void add(DataSource ds, long key, String title, String body) {
        ds.add(0, TITLE, key, title);
        ds.details.put(key, body);
    }

    private static NetworkScanner runScan(DataSource ds, String rat, long cursor) throws Exception {
        HostBindings host = new HostBindings(Header.class, DataSource.class, Property.class, Property.Iterator.class);
        CellReader reader = new CellReader(host, ds, 0, cursor);
        NetworkScanner scan = new NetworkScanner(host);
        scan.update(reader, rat, 1000L);
        for (int i = 0; i < 4; i++) scan.scan(reader, 1000L + i * 500L, true, () -> true);
        return scan;
    }

    private static DataSource abaSource() {
        DataSource ds = new DataSource();
        ds.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 100, 504990);
        ds.add(0, "NR5G::Serving_Cell::NR_PCI", 100, 11);
        ds.add(0, "NR5G::Serving_Cell::NR_CellID", 100, 1L);
        ds.add(0, "NR5G::Serving_Cell::NR_CellID", 200, 2L);
        ds.add(0, "NR5G::Serving_Cell::NR_CellID", 300, 1L);
        return ds;
    }

    // ---------------------------------------------------------------- 3.1 same ARFCN+PCI A->B->A

    @Test
    public void testAbaReturnAttributesNoCellIdReconfigToCurrentStation() throws Exception {
        DataSource ds = abaSource();
        add(ds, 101, "SIB1", sib(1));
        add(ds, 201, "SIB1", sib(2));
        add(ds, 301, RECONFIG, ER);
        NetworkScanner scan = runScan(ds, "NR-SA", 310);
        assertEquals("A (back again at 300) must own reconfig 301", "爱立信", scan.result().nrVendor);
        ResultSnapshot b = scan.engine().getResult(ctxWithId("2"));
        assertNull("B must not receive A's dedicated evidence", b.nrVendor);
    }

    @Test
    public void testRepeatedAbabRoundTripsOutOfOrderIngestion() {
        NetworkIdEngine e = new NetworkIdEngine();
        // Deliberately shuffled: newest first, then history (mimics backward scan batches + manual review)
        e.ingest(SignalingParser.parse("SIB1", sib(2)), C, 400L);
        e.ingest(SignalingParser.parse("SIB1", sib(1)), C, 300L);
        e.ingest(SignalingParser.parse(RECONFIG, ER), C, 210L);
        e.ingest(SignalingParser.parse("SIB1", sib(2)), C, 200L);
        e.ingest(SignalingParser.parse(RECONFIG, ZTE), C, 110L);
        e.ingest(SignalingParser.parse("SIB1", sib(1)), C, 100L);
        e.ingest(SignalingParser.parse("SIB1", sib(1)), C, 305L); // repeated SIB1 of the same visit
        assertEquals("中兴", e.getResult(ctxWithId("1")).nrVendor);
        assertEquals("爱立信", e.getResult(ctxWithId("2")).nrVendor);
        // Manual re-read of old A history must not leak into B
        e.ingest(SignalingParser.parse(RECONFIG, ZTE), C, 111L);
        assertEquals("爱立信", e.getResult(ctxWithId("2")).nrVendor);
        // Repeated SIB1 in the same visit keeps the dedicated evidence
        assertEquals("中兴", e.getResult(ctxWithId("0x1")).nrVendor);
        assertTrue(e.getResult(ctxWithId("1")).hasSufficientNrSignaling("NR-SA"));
    }

    @Test
    public void testLteEciAbaReturnKeepsEachStationVendor() throws Exception {
        String hw = "LTE RRC OTA Packet\n Physical Cell Id : 100\n Frequency : 1850\ndeltaFList-PUCCH {\n"
                + "  deltaF-PUCCH-Format1 deltaF0,\n  deltaF-PUCCH-Format1b deltaF3,\n"
                + "  deltaF-PUCCH-Format2 deltaF1,\n  deltaF-PUCCH-Format2a deltaF2,\n  deltaF-PUCCH-Format2b deltaF2\n}";
        String zte = hw.replace("Format1 deltaF0", "Format1 deltaF2");
        DataSource ds = new DataSource();
        ds.add(0, "LTE::Serving_Cell::LTE_EARFCN_PCell_DL", 100, 1850);
        ds.add(0, "LTE::Serving_Cell::LTE_PCI_PCell", 100, 100);
        ds.add(0, "LTE::Serving_Cell::LTE_Uu_RRC_ECI", 100, 1001L);
        ds.add(0, "LTE::Serving_Cell::LTE_Uu_RRC_ECI", 200, 2002L);
        ds.add(0, "LTE::Serving_Cell::LTE_Uu_RRC_ECI", 300, 1001L);
        add(ds, 105, "System Information: sib2", hw);
        add(ds, 205, "System Information: sib2", zte);
        assertEquals("华为", runScan(ds, "LTE", 310).result().lteVendor);
        assertEquals("中兴", runScan(ds, "LTE", 250).result().lteVendor);
        assertEquals("华为", runScan(ds, "LTE", 150).result().lteVendor);
    }

    // ---------------------------------------------------------------- 3.2 per-message capability combos

    @Test
    public void testMfbiBandsFromSeparateEnquiriesDoNotConfirmEricsson() {
        NetworkIdEngine e = new NetworkIdEngine();
        e.ingest(SignalingParser.parse("UECapabilityEnquiry", cap("    frequencyBandListFilter\n     [0]\n      bandNR : 41\n")), C, 100L);
        e.ingest(SignalingParser.parse("UECapabilityEnquiry", cap("    frequencyBandListFilter\n     [0]\n      bandNR : 90\n")), C, 200L);
        assertNull(e.getResult(C).nrVendor);

        NetworkIdEngine ok = new NetworkIdEngine();
        ok.ingest(SignalingParser.parse("UECapabilityEnquiry", cap("    frequencyBandListFilter\n     [0]\n      bandNR : 41\n"
                + "     [1]\n      bandNR : 90\n")), C, 100L);
        ResultSnapshot snap = ok.getResult(C);
        assertEquals("Single-message MFBI is a strong feature that confirms alone", "爱立信", snap.nrVendor);
        assertEquals(ConfidenceLevel.CONFIRMED, snap.confidenceLevel);
    }

    @Test
    public void testHuaweiMaxCarrierAndSulMustComeFromSameEnquiry() {
        NetworkIdEngine e = new NetworkIdEngine();
        e.ingest(SignalingParser.parse("UECapabilityEnquiry", cap("    maxCarriersRequestedDL : 4\n"
                + "    frequencyBandListFilter\n     [0]\n      bandNR : 78\n")), C, 100L);
        e.ingest(SignalingParser.parse("UECapabilityEnquiry", cap("    frequencyBandListFilter\n     [0]\n      bandNR : 80\n")), C, 200L);
        assertNotEquals("华为", e.getResult(C).nrVendor);
        for (String ev : e.getResult(C).nrEvidence) assertFalse(ev.contains("最大载波数 + SUL"));

        NetworkIdEngine ok = new NetworkIdEngine();
        ok.ingest(SignalingParser.parse("UECapabilityEnquiry", cap("    maxCarriersRequestedDL : 4\n"
                + "    frequencyBandListFilter\n     [0]\n      bandNR : 78\n     [1]\n      bandNR : 80\n")), C, 100L);
        ResultSnapshot snap = ok.getResult(C);
        assertEquals("华为", snap.nrVendor);
        assertEquals(ConfidenceLevel.CONFIRMED, snap.confidenceLevel);
        assertTrue(snap.formatDetailLines("NR-SA").contains(" · 能力查询含最大载波数 + SUL频段(n80/n81/n83等)（+6）"));
    }

    // ---------------------------------------------------------------- 3.4 SIB1 replacement semantics

    @Test
    public void testSib1SulAloneConfirmsHuaweiAndCompleteUpdateRevokesIt() {
        NetworkIdEngine e = new NetworkIdEngine();
        e.setRatHint("NR-SA");
        String sul = "  supplementaryUplink\n   frequencyInfoUL\n    absoluteFrequencyPointA : 340000\n";
        e.ingest(SignalingParser.parse("SIB1", sib(1, sul)), C, 100L);
        ResultSnapshot s1 = e.getResult(C);
        assertEquals("SIB1 SUL (5 pts, strong) must confirm Huawei alone", "华为", s1.nrVendor);
        assertEquals(ConfidenceLevel.CONFIRMED, s1.confidenceLevel);
        assertEquals("已配置", s1.sulDetail);
        assertTrue(s1.formatDetailLines("NR-SA").contains(" · SIB1配置了SUL（+5）"));

        // Truncated SIB1 and partial container must NOT revoke
        e.ingest(SignalingParser.parse("SIB1", HEAD + "bcch-dl-sch -> c1 -> systemInformationBlockType1\n"
                + " cellAccessRelatedInfo\n  plmn-IdentityInfoList\n   [0]\n    cellIdentity :"), C, 150L);
        e.ingest(SignalingParser.parse("SIB1", "servingCellConfigCommon\n  p0-nominal : -100\n"), C, 160L);
        // Older complete SIB1 (msgKey 90) without SUL must not override the newer config
        e.ingest(SignalingParser.parse("SIB1", sib(1)), C, 90L);
        assertEquals("华为", e.getResult(C).nrVendor);
        assertEquals("已配置", e.getResult(C).sulDetail);

        // Newer COMPLETE SIB1 without SUL revokes the old SUL feature and its score
        e.ingest(SignalingParser.parse("SIB1", sib(1)), C, 200L);
        ResultSnapshot s2 = e.getResult(C);
        assertNull(s2.nrVendor);
        assertEquals("未配置", s2.sulDetail);
    }

    @Test
    public void testSib1UpdateRevokesRanacAndKeepsDedicatedEvidence() {
        NetworkIdEngine e = new NetworkIdEngine();
        e.ingest(SignalingParser.parse("SIB1", sib(1, "  ranac : 7\n").replace("cellIdentity", "ranac : 7\n    cellIdentity")), C, 100L);
        assertEquals("疑似中兴", e.getResult(C).nrVendor);
        e.ingest(SignalingParser.parse(RECONFIG, ER), C, 150L);
        e.ingest(SignalingParser.parse("SIB1", sib(1)), C, 200L);
        ResultSnapshot snap = e.getResult(C);
        assertEquals("Dedicated reconfig evidence of the same visit survives a SIB1 update", "爱立信", snap.nrVendor);
        for (String ev : snap.nrEvidence) assertFalse(ev.contains("ranac"));
    }

    // ---------------------------------------------------------------- 3.3 cache expiry

    @Test
    public void testExpiredEvidenceIsNotRevivedByOrdinarySib1() {
        long[] now = {1_000_000L};
        NetworkIdEngine e = new NetworkIdEngine();
        e.setSessionMeta("实时扫描", NetworkIdEngine.DEFAULT_CACHE_TTL_MS, () -> now[0]);
        e.ingest(SignalingParser.parse("SIB1", sib(1)), C, 100L);
        e.ingest(SignalingParser.parse(RECONFIG, ER), C, 110L);
        assertEquals("爱立信", e.getResult(C).nrVendor);

        now[0] += NetworkIdEngine.DEFAULT_CACHE_TTL_MS + 1_000L;
        assertNull(e.getResult(C).nrVendor);
        now[0] += 1_000L;
        e.ingest(SignalingParser.parse("SIB1", sib(1)), C, 500L);
        assertNull("Ordinary SIB1 must not revive expired Ericsson evidence", e.getResult(C).nrVendor);

        // Fresh dedicated signaling re-establishes the result normally
        e.ingest(SignalingParser.parse(RECONFIG, ER), C, 510L);
        assertEquals("爱立信", e.getResult(C).nrVendor);
    }

    @Test
    public void testPeriodicSib1DoesNotExtendDedicatedEvidenceLifetime() {
        long[] now = {5_000_000L};
        NetworkIdEngine e = new NetworkIdEngine();
        e.setSessionMeta("实时扫描", NetworkIdEngine.DEFAULT_CACHE_TTL_MS, () -> now[0]);
        e.ingest(SignalingParser.parse(RECONFIG, ER), C, 10L);
        long key = 20L;
        for (int i = 0; i < 4; i++) {
            now[0] += 10L * 60_000L;
            e.ingest(SignalingParser.parse("SIB1", sib(1)), C, key++);
        }
        ResultSnapshot snap = e.getResult(C);
        assertNotEquals("40 min old dedicated evidence must be expired despite fresh SIB1", "爱立信", snap.nrVendor);
        assertTrue(snap.hasNrSib1);

        // Within the TTL the cached result is reused as before
        NetworkIdEngine e2 = new NetworkIdEngine();
        long[] t2 = {1L};
        e2.setSessionMeta("实时扫描", NetworkIdEngine.DEFAULT_CACHE_TTL_MS, () -> t2[0]);
        e2.ingest(SignalingParser.parse(RECONFIG, ER), C, 10L);
        t2[0] += 20L * 60_000L;
        assertEquals("爱立信", e2.getResult(C).nrVendor);
    }

    @Test
    public void testReplaySessionHasNoWallClockExpiry() {
        long[] now = {1L};
        NetworkIdEngine e = new NetworkIdEngine();
        e.setSessionMeta("回放扫描", 0L, () -> now[0]);
        e.ingest(SignalingParser.parse(RECONFIG, ER), C, 10L);
        now[0] += 5L * 60L * 60_000L;
        assertEquals("爱立信", e.getResult(C).nrVendor);
    }

    // ---------------------------------------------------------------- 3.5 Cell ID strict matching

    @Test
    public void testKnownMismatchingCellIdNeverFallsBackToOtherStation() {
        NetworkIdEngine e = new NetworkIdEngine();
        e.ingest(SignalingParser.parse("SIB1", sib(1)), C, 100L);
        e.ingest(SignalingParser.parse(RECONFIG, ER), C, 110L);
        assertEquals("爱立信", e.getResult(ctxWithId("1")).nrVendor);      // decimal
        assertEquals("爱立信", e.getResult(ctxWithId("0x1")).nrVendor);    // hex
        assertEquals("爱立信", e.getResult(ctxWithId(bin(1))).nrVendor);   // binary cellIdentity
        assertNull(e.getResult(ctxWithId("2")).nrVendor);
        assertNull(e.getResult(ctxWithId("2")).tddSlot);
        // Missing Cell ID keeps the verified safe fallback
        assertEquals("爱立信", e.getResult(C).nrVendor);
    }

    @Test
    public void testUnlabeledTimelineStillServesHeaderCellId() {
        NetworkIdEngine e = new NetworkIdEngine();
        e.ingest(SignalingParser.parse(RECONFIG, ER), C, 110L);
        assertEquals("No station is labeled yet: safe fallback", "爱立信", e.getResult(ctxWithId("5")).nrVendor);
    }

    // ---------------------------------------------------------------- replay rewind / fast-forward

    @Test
    public void testReplayRewindFastForwardAndRescanStayOnTimeline() throws Exception {
        DataSource ds = abaSource();
        add(ds, 101, "SIB1", sib(1));
        add(ds, 110, RECONFIG, ZTE);
        add(ds, 201, "SIB1", sib(2));
        add(ds, 210, RECONFIG, ER);
        add(ds, 301, "SIB1", sib(1));
        assertEquals("中兴", runScan(ds, "NR-SA", 150).result().nrVendor);
        assertEquals("爱立信", runScan(ds, "NR-SA", 250).result().nrVendor);
        NetworkScanner back = runScan(ds, "NR-SA", 350);
        assertEquals("Back on A: A's earlier evidence is reused", "中兴", back.result().nrVendor);
        assertTrue(back.result().servedFromCache);
        assertTrue(back.result().formatDetailLines("NR-SA").contains("5G设备商：中兴（缓存）"));
        assertEquals("中兴", runScan(ds, "NR-SA", 150).result().nrVendor);
    }

    // ---------------------------------------------------------------- scoring display

    @Test
    public void testEvidenceShowsEffectivePointsWithHalfPointsAndNoDuplicates() {
        NetworkIdEngine e = new NetworkIdEngine();
        String nokia = "servingCellConfigCommon\n  p0-nominal : -110\n  p0-NominalWithGrant : -100\n";
        e.ingest(SignalingParser.parse("SIB1", nokia), C, 100L);
        e.ingest(SignalingParser.parse("SIB1", nokia), C, 101L);
        ResultSnapshot snap = e.getResult(C);
        assertEquals("疑似诺基亚", snap.nrVendor);
        List<String> lines = snap.formatDetailLines("NR-SA");
        assertTrue(lines.toString(), lines.contains(" · p0=-110/-100（+2.5）"));
        int count = 0;
        for (String l : lines) if (l.contains("p0=-110/-100")) count++;
        assertEquals(1, count);
        assertFalse(String.join("\n", lines).contains("疑似诺基亚（疑似）"));
    }

    @Test
    public void testConflictShowsCandidateScoresButConfirmedDoesNot() {
        NetworkIdEngine e = new NetworkIdEngine();
        e.ingest(SignalingParser.parse("SIB1", "servingCellConfigCommon\n  p0-nominal : -100\n  p0-NominalWithGrant : -74\n"), C, 100L);
        ResultSnapshot conflict = e.getResult(C);
        assertEquals("华为/大唐", conflict.nrVendor);
        assertEquals(ConfidenceLevel.CONFLICT, conflict.confidenceLevel);
        // Conflict line uses spaced "华为 / 大唐" in details while nrVendor stays "华为/大唐"
        assertTrue(conflict.formatDetailLines("NR-SA").contains("5G设备商：华为 / 大唐"));
        assertTrue(conflict.formatDetailLines("NR-SA").contains("候选评分：华为 2分，大唐 2分"));

        NetworkIdEngine c2 = new NetworkIdEngine();
        c2.ingest(SignalingParser.parse("SIB1", "servingCellConfigCommon\n  p0-nominal : -76\n  p0-NominalWithGrant : -96\n"), C, 100L);
        c2.ingest(SignalingParser.parse(RECONFIG, RRC + "  spCellConfig\n   spCellConfigDedicated\n    initialDownlinkBWP\n"
                + "     pdcch-Config -> setup\n      pdcch-DMRS-ScramblingID : 11\n"), C, 110L);
        ResultSnapshot confirmed = c2.getResult(C);
        assertEquals("中兴", confirmed.nrVendor);
        for (String l : confirmed.formatDetailLines("NR-SA")) assertFalse(l.startsWith("候选评分"));
    }

    // ---------------------------------------------------------------- 4.1 hidden vendor never leaks

    @Test
    public void testHiddenVendorDoesNotLeakThroughAnyView() {
        NetworkIdEngine e = new NetworkIdEngine();
        e.setRatHint("NR-SA");
        e.ingest(SignalingParser.parse(RECONFIG, ER), C, 110L);
        ResultSnapshot snap = e.getResult(C);
        assertEquals("爱立信", snap.nrVendor);
        String all = String.join("\n", snap.formatDetailLines("NR-SA", true, "采集中", null, "(6s后确认)"))
                + "\n" + String.join("\n", snap.formatAdvancedLines("NR-SA", true, "采集中"))
                + "\n" + snap.formatCompactSummary("NR-SA", true, "采集中");
        assertFalse(all, all.contains("爱立信"));
        assertTrue(all.contains("5G设备商：采集中（6s）"));
        String open = String.join("\n", snap.formatAdvancedLines("NR-SA", false, null));
        assertTrue(open.contains("爱立信"));
    }

    // ---------------------------------------------------------------- 4.2 export snapshot

    @Test
    public void testExportUsesFrozenSnapshotEvenIfResultChanges() {
        NetworkIdEngine e = new NetworkIdEngine();
        e.ingest(SignalingParser.parse(RECONFIG, ER), C, 110L);
        SampleExporter.Snapshot frozen = SampleExporter.freeze(e.getResult(C), C, "NR-SA", "1.3.0", false, 1234L, 99);
        String preview = frozen.build("").toJson();
        // Station / signaling changes while the preview dialog is open
        CellContext other = new CellContext("46001", null, null, 627264, 22);
        e.ingest(SignalingParser.parse(RECONFIG, ZTE.replace("504990", "627264").replace(": 11", ": 22")), other, 200L);
        ExportSample exported = frozen.build("人工标注");
        assertEquals(preview.replace("\"userLabel\": \"\"", ""),
                exported.toJson().replace("\"userLabel\": \"人工标注\"", ""));
        assertEquals("爱立信", exported.nrVendor);
    }

    // ---------------------------------------------------------------- 1.2.4-style detail states

    @Test
    public void testCompactDetailLayoutStates() {
        NetworkIdEngine e = new NetworkIdEngine();
        e.setRatHint("NR-SA");
        e.ingest(SignalingParser.parse("SIB1", sib(1, "  ssb-PositionsInBurst\n   inOneGroup : '11111111'B\n"
                + "  tdd-UL-DL-ConfigurationCommon\n   referenceSubcarrierSpacing : kHz30\n   pattern1\n"
                + "    dl-UL-TransmissionPeriodicity : ms5\n    nrofDownlinkSlots : 7\n    nrofDownlinkSymbols : 6\n"
                + "    nrofUplinkSlots : 2\n    nrofUplinkSymbols : 4\n")
                + "  redCap-ConfigCommon-r17\n  cellBarredRedCap1Rx-r17 : notBarred\n  cellBarredRedCap2Rx-r17 : notBarred\n"), C, 100L);
        e.ingest(SignalingParser.parse(RECONFIG, ER), C, 110L);
        List<String> lines = e.getResult(C).formatDetailLines("NR-SA");
        assertEquals("5G设备商：爱立信", lines.get(0));
        assertTrue(lines.toString(), lines.contains("SSB波束：8（广播）"));
        assertTrue(lines.toString(), lines.contains("RedCap：1Rx、2Rx"));
        assertTrue(lines.toString(), lines.contains("SUL：未配置"));
        for (String l : lines) {
            assertFalse(l.startsWith("当前制式"));
            assertFalse(l.startsWith("信令完整性"));
            assertFalse(l.startsWith("小区角色"));
            assertFalse(l.startsWith("结果来源"));
        }
        // Unknown: no NR evidence at all -> no vendor line; LTE mode shows no NR fields
        assertTrue(new NetworkIdEngine().getResult(C).formatDetailLines("NR-SA").isEmpty());
        for (String l : e.getResult(C).formatDetailLines("LTE")) {
            assertFalse(l.startsWith("SSB") || l.startsWith("RedCap") || l.startsWith("SUL") || l.startsWith("5G"));
        }
        // Unrecognised but signaling present
        NetworkIdEngine plain = new NetworkIdEngine();
        plain.ingest(SignalingParser.parse("SIB1", sib(1)), C, 100L);
        assertTrue(plain.getResult(C).formatDetailLines("NR-SA").contains("5G设备商：未识别"));
    }

    @Test
    public void testRedCapMissingIsHiddenNotUnsupported() {
        NetworkIdEngine e = new NetworkIdEngine();
        e.ingest(SignalingParser.parse("SIB1", sib(1)), C, 100L);
        for (String l : e.getResult(C).formatDetailLines("NR-SA")) {
            assertFalse(l.startsWith("RedCap"));
        }
        NetworkIdEngine barred = new NetworkIdEngine();
        barred.ingest(SignalingParser.parse("SIB1", sib(1, "  redCap-ConfigCommon-r17\n  cellBarredRedCap1Rx-r17 : barred\n"
                + "  cellBarredRedCap2Rx-r17 : notBarred\n")), C, 100L);
        assertTrue(barred.getResult(C).formatDetailLines("NR-SA").contains("RedCap：仅2Rx"));

        NetworkIdEngine bothBarred = new NetworkIdEngine();
        bothBarred.ingest(SignalingParser.parse("SIB1", sib(1, "  redCap-ConfigCommon-r17\n  cellBarredRedCap1Rx-r17 : barred\n"
                + "  cellBarredRedCap2Rx-r17 : barred\n")), C, 100L);
        assertTrue(bothBarred.getResult(C).formatDetailLines("NR-SA").contains("RedCap：禁止接入"));
    }

    // ---------------------------------------------------------------- extra Section 10 & 11 checks

    @Test
    public void testSib1SulBandDisplayedOnlyFromSib1NeverFromCapabilityEnquiry() {
        NetworkIdEngine eCapOnly = new NetworkIdEngine();
        eCapOnly.setRatHint("NR-SA");
        eCapOnly.ingest(SignalingParser.parse("SIB1", sib(1)), C, 100L);
        eCapOnly.ingest(SignalingParser.parse("UECapabilityEnquiry",
                cap("    maxCarriersRequestedDL : 4\n    frequencyBandListFilter\n     [0]\n      bandNR : 80\n")), C, 110L);
        ResultSnapshot sCap = eCapOnly.getResult(C);
        assertEquals("华为", sCap.nrVendor);
        assertEquals("Capability enquiry SUL band must NOT claim cell SUL is configured", "未配置", sCap.sulDetail);
        assertNotNull(sCap.sulCapabilityNote);
        assertTrue(sCap.sulCapabilityNote.contains("n80"));

        NetworkIdEngine eSibSulBand = new NetworkIdEngine();
        eSibSulBand.setRatHint("NR-SA");
        String sulN80 = "  supplementaryUplink\n   frequencyInfoUL\n    frequencyBandList\n     [0]\n      freqBandIndicatorNR : 80\n";
        eSibSulBand.ingest(SignalingParser.parse("SIB1", sib(1, sulN80)), C, 100L);
        ResultSnapshot sSib = eSibSulBand.getResult(C);
        assertEquals("华为", sSib.nrVendor);
        assertEquals("已配置（n80）", sSib.sulDetail);
        assertTrue(sSib.formatDetailLines("NR-SA").contains("SUL：已配置（n80）"));
    }

    @Test
    public void testZteN95N98AndDatangCapCombosMustNotStitchAcrossEnquiries() {
        // ZTE n95 + n98 in separate enquiries MUST NOT combine into strong ZTE SUL rule
        NetworkIdEngine zSplit = new NetworkIdEngine();
        zSplit.ingest(SignalingParser.parse("UECapabilityEnquiry", cap("    frequencyBandListFilter\n     [0]\n      bandNR : 95\n")), C, 100L);
        zSplit.ingest(SignalingParser.parse("UECapabilityEnquiry", cap("    frequencyBandListFilter\n     [0]\n      bandNR : 98\n")), C, 200L);
        assertNull(zSplit.getResult(C).nrVendor);

        // Same enquiry n95 + n98 still confirms ZTE
        NetworkIdEngine zSame = new NetworkIdEngine();
        zSame.ingest(SignalingParser.parse("UECapabilityEnquiry",
                cap("    frequencyBandListFilter\n     [0]\n      bandNR : 95\n     [1]\n      bandNR : 98\n")), C, 100L);
        assertEquals("中兴", zSame.getResult(C).nrVendor);

        // Datang maxCarriers in msg1 + band list in msg2 MUST NOT stitch
        NetworkIdEngine dtSplit = new NetworkIdEngine();
        dtSplit.ingest(SignalingParser.parse("UECapabilityEnquiry", cap("    maxCarriersRequestedDL : 4\n")), C, 100L);
        dtSplit.ingest(SignalingParser.parse("UECapabilityEnquiry", cap("    frequencyBandListFilter\n     [0]\n      bandNR : 78\n")), C, 200L);
        assertNull(dtSplit.getResult(C).nrVendor);
    }

    @Test
    public void testOlderPartialSib1DoesNotResurrectRevokedConfig() {
        NetworkIdEngine e = new NetworkIdEngine();
        String sul = "  supplementaryUplink\n   frequencyInfoUL\n    absoluteFrequencyPointA : 340000\n";
        e.ingest(SignalingParser.parse("SIB1", sib(1, sul)), C, 100L);
        assertEquals("华为", e.getResult(C).nrVendor);
        // Newer complete SIB1 revokes SUL
        e.ingest(SignalingParser.parse("SIB1", sib(1)), C, 200L);
        assertNull(e.getResult(C).nrVendor);
        // Re-reading an older partial SIB1 fragment (key 90 < 200) must NOT resurrect SUL or ranac!
        e.ingest(SignalingParser.parse("SIB1",
                "servingCellConfigCommon\n  supplementaryUplink : {}\n  ranac : 7\n"), C, 90L);
        assertNull(e.getResult(C).nrVendor);
        assertEquals("未配置", e.getResult(C).sulDetail);
    }

    @Test
    public void testMonotonicDedicatedUpdatesAndZpReAddAfterOlderRelease() {
        NetworkIdEngine e = new NetworkIdEngine();
        // ZP-CSI-RS released at key 100, then RE-ADDED at key 200 -> must stay active!
        e.ingest(SignalingParser.parse(RECONFIG, RRC + "  spCellConfig\n   spCellConfigDedicated\n"
                + "    initialDownlinkBWP\n     zp-CSI-RS-ResourceToReleaseList\n      [0] : 12\n"), C, 100L);
        e.ingest(SignalingParser.parse(RECONFIG, RRC + "  spCellConfig\n   spCellConfigDedicated\n"
                + "    initialDownlinkBWP\n     zp-CSI-RS-ResourceToAddModList\n"
                + "      [0]\n       zp-CSI-RS-ResourceId : 12\n      [1]\n       zp-CSI-RS-ResourceId : 13\n"
                + "      [2]\n       zp-CSI-RS-ResourceId : 16\n      [3]\n       zp-CSI-RS-ResourceId : 17\n"
                + "      [4]\n       zp-CSI-RS-ResourceId : 18\n      [5]\n       zp-CSI-RS-ResourceId : 19\n"), C, 200L);
        assertEquals("疑似爱立信", e.getResult(C).nrVendor);
        assertTrue(e.getResult(C).nrEvidence.toString().contains("ZP-CSI-RS"));

        // Older MAC message (key 50) must NOT overwrite newer Huawei MAC (key 200)
        NetworkIdEngine eMac = new NetworkIdEngine();
        eMac.ingest(SignalingParser.parse(RECONFIG, RRC + "  mac-CellGroupConfig\n"
                + "   schedulingRequestConfig\n    schedulingRequestToAddModList\n     [0]\n      sr-ProhibitTimer : ms16\n"
                + "   phr-Config -> setup\n    phr-Tx-PowerFactorChange : dB1\n    phr-ModeOtherCG : virtual\n"), C, 200L);
        eMac.ingest(SignalingParser.parse(RECONFIG, RRC + "  mac-CellGroupConfig\n"
                + "   schedulingRequestConfig\n    schedulingRequestToAddModList\n     [0]\n      sr-ProhibitTimer : ms1\n"), C, 50L);
        assertEquals("华为", eMac.getResult(C).nrVendor);
    }

    @Test
    public void testScannerRewindClearsFutureKeysAndFastForwardGapResumes() throws Exception {
        HostBindings host = new HostBindings(Header.class, DataSource.class, Property.class, Property.Iterator.class);
        // 1. Direct scanner reuse across rewind: future key 210 must disappear when rewinding to 150
        DataSource ds = abaSource();
        add(ds, 101, "SIB1", sib(1));
        add(ds, 110, RECONFIG, ZTE);
        add(ds, 201, "SIB1", sib(1)); // same cell A updated later at 210
        add(ds, 210, RECONFIG, ER);
        NetworkScanner scan = new NetworkScanner(host);
        CellReader rLate = new CellReader(host, ds, 0, 250);
        scan.update(rLate, "NR-SA", 1000L);
        scan.scan(rLate, 1000L, true, () -> true);
        assertEquals("爱立信", scan.result().nrVendor);

        CellReader rEarly = new CellReader(host, ds, 0, 150);
        scan.update(rEarly, "NR-SA", 2000L);
        scan.scan(rEarly, 2000L, true, () -> true);
        assertEquals("Rewind must clear future Ericsson evidence at key 210", "中兴", scan.result().nrVendor);

        // 2. Fast-forward jump > 400 messages: gap between previousMax (50) and cursor (520) must be scanned completely
        DataSource ff = new DataSource();
        ff.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 1, 504990);
        ff.add(0, "NR5G::Serving_Cell::NR_PCI", 1, 11);
        add(ff, 10, "SIB1", sib(1));
        for (int k = 11; k <= 50; k++) add(ff, k, "Paging", "unused");
        add(ff, 70, RECONFIG, ZTE); // sits in the fast-forward gap (>400 behind cursor 520!)
        for (int k = 71; k <= 520; k++) add(ff, k, "Paging", "unused");

        NetworkScanner ffScan = new NetworkScanner(host);
        CellReader r50 = new CellReader(host, ff, 0, 50);
        ffScan.update(r50, "NR-SA", 1000L);
        ffScan.scan(r50, 1000L, true, () -> true);
        assertNull(ffScan.result().nrVendor);

        CellReader r520 = new CellReader(host, ff, 0, 520);
        ffScan.update(r520, "NR-SA", 2000L);
        for (int i = 0; i < 6 && !"中兴".equals(ffScan.result().nrVendor); i++) {
            ffScan.scan(r520, 2000L + i * 400L, true, () -> true);
        }
        assertEquals("Fast-forward jump >400 keys must still scan gap key 70", "中兴", ffScan.result().nrVendor);
    }

    @Test
    public void testScoringGroupCapHalfPointAndHiddenExportRedaction() {
        // Ericsson PUCCH sets (5.0) + SR 31 (3.0) = raw 8.0, capped by PUCCH group cap 7.0 -> SR 31 effective is +2!
        NetworkIdEngine e = new NetworkIdEngine();
        e.ingest(SignalingParser.parse(RECONFIG, RRC + "  spCellConfig\n   spCellConfigDedicated\n"
                + "    uplinkConfig\n     initialUplinkBWP\n      pucch-Config -> setup\n"
                + "       resourceSetToAddModList\n"
                + "        [0]\n         pucch-ResourceSetId : 0\n         resourceList { 0, 1, 2, 3, 4, 5, 6, 7 }\n"
                + "        [1]\n         pucch-ResourceSetId : 1\n         resourceList { 8, 9 }\n"
                + "       schedulingRequestResourceToAddModList\n        [0]\n         resource : 31\n"), C, 100L);
        ResultSnapshot snap = e.getResult(C);
        assertEquals("爱立信", snap.nrVendor);
        List<String> lines = snap.formatDetailLines("NR-SA");
        assertTrue(lines.toString(), lines.contains(" · PUCCH资源集(集0=0-7, 集1=8-9)（+5）"));
        assertTrue("Effective capped score must be +2, NOT raw +3",
                lines.contains(" · SR使用PUCCH资源31（+2）"));

        // Hidden-vendor freeze must redact nrVendor & facts from exported sample
        SampleExporter.Snapshot hiddenFrozen = SampleExporter.freeze(snap, C, "NR-SA", "1.3.0", false, 500L, 47, true);
        ExportSample hiddenExport = hiddenFrozen.build("采集中备注");
        assertNull(hiddenExport.nrVendor);
        assertTrue(hiddenExport.facts.isEmpty());
        assertFalse(hiddenExport.toJson().contains("爱立信"));

        // Low-score exact tie (RRC seg: Ericsson 1.0 vs Nokia 1.0) must NOT force a vendor
        NetworkIdEngine tie = new NetworkIdEngine();
        tie.ingest(SignalingParser.parse("UECapabilityEnquiry", cap("    rrc-SegAllowed-r16 : enabled\n")), C, 100L);
        assertNull(tie.getResult(C).nrVendor);
        assertEquals(ConfidenceLevel.CONFLICT, tie.getResult(C).confidenceLevel);

        // 4G LTE evidence keeps original text without fabricated scores
        NetworkIdEngine lte = new NetworkIdEngine();
        lte.setRatHint("LTE");
        CellContext lteCtx = new CellContext("46000", 1850, 100, null, null);
        lte.ingest(SignalingParser.parse("System Information: sib2",
                "LTE RRC OTA Packet\n Physical Cell Id : 100\n Frequency : 1850\ndeltaFList-PUCCH {\n"
                        + "  deltaF-PUCCH-Format1 deltaF0,\n  deltaF-PUCCH-Format1b deltaF3,\n"
                        + "  deltaF-PUCCH-Format2 deltaF1,\n  deltaF-PUCCH-Format2a deltaF2,\n  deltaF-PUCCH-Format2b deltaF2\n}"), lteCtx, 100L);
        List<String> lteLines = lte.getResult(lteCtx).formatDetailLines("LTE");
        assertTrue(lteLines.contains("4G设备商：华为"));
        assertTrue(lteLines.contains("4G识别依据："));
        for (String l : lteLines) {
            assertFalse("4G evidence must not invent fake (+N) score", l.contains("（+"));
        }
    }
}
