package com.nsgmod.networkid;

import com.nsgmod.networkid.HostBindingsTest.*;
import com.nsgmod.networkid.NetworkIdEngine.CellContext;
import com.nsgmod.networkid.NetworkIdEngine.ResultSnapshot;
import com.nsgmod.networkid.SignalingModels.CompletenessState;
import com.nsgmod.networkid.SignalingParser.ParsedSignaling;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * Comprehensive 1.3.0 regression suite with real assertions preventing all 7 withdrawn-1.3.0
 * regressions and verifying all 8 pre-existing 1.2.4 bug fixes and boundary conditions.
 */
public class Regression130Test {
    private static final String TITLE = "Common::Message::Message_Title";
    private static final String RECONFIG = "DL_DCCH / RRCReconfiguration";
    private static final String HEAD = "NR5G RRC OTA Packet\n Physical Cell Id : 11\n Frequency : 504990\n";
    private static final String RRC = HEAD + "dl-dcch -> c1 -> rrcReconfiguration\n masterCellGroup\n";
    private static final String ZTE_NEW = RRC + "  spCellConfig\n   spCellConfigDedicated\n    pucch-PowerControl\n"
            + "     deltaF-PUCCH-f0 : 0\n     deltaF-PUCCH-f1 : -3\n     deltaF-PUCCH-f2 : 6\n"
            + "     deltaF-PUCCH-f3 : 0\n     deltaF-PUCCH-f4 : 0\n";
    private static final String ZTE_OLD = RRC + "  spCellConfig\n   spCellConfigDedicated\n    pucch-PowerControl\n"
            + "     deltaF-PUCCH-f0 : 0\n     deltaF-PUCCH-f1 : -6\n     deltaF-PUCCH-f2 : 7\n"
            + "     deltaF-PUCCH-f3 : 0\n     deltaF-PUCCH-f4 : 0\n";
    private static final String ER = RRC + "  spCellConfig\n   spCellConfigDedicated\n    initialDownlinkBWP\n"
            + "     pdcch-Config -> setup\n      pdcch-DMRS-ScramblingID : 1019\n";
    private static final CellContext C = new CellContext("46000", null, null, 504990, 11);

    private static String sib(int id) {
        return HEAD + " Pdu Number : BCCH_DL_SCH\nbcch-dl-sch -> c1 -> systemInformationBlockType1\n"
                + " cellAccessRelatedInfo\n  plmn-IdentityInfoList\n   [0]\n    cellIdentity : '"
                + String.format("%36s", Integer.toBinaryString(id)).replace(' ', '0')
                + "'B\n servingCellConfigCommon\n  p0-nominal : -100\n";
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
        scan.scan(reader, 1000L, true, () -> true);
        return scan;
    }

    // -----------------------------------------------------------------------
    // 1. PCI & ARFCN validation + NR/LTE inter-frequency isolation (Regressions #1, #2)
    // -----------------------------------------------------------------------

    @Test
    public void testNrInvalidPciInterFreqDoesNotContaminateCurrentCell() throws Exception {
        DataSource ds = new DataSource();
        ds.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 1, 504990);
        ds.add(0, "NR5G::Serving_Cell::NR_PCI", 1, 11);
        add(ds, 100, "SIB1", sib(1));
        String badPkt = "NR5G RRC OTA Packet\n Physical Cell Id : 65535\n Frequency : 635424\n"
                + "dl-dcch -> c1 -> rrcReconfiguration\n masterCellGroup\n  spCellConfig\n"
                + "   spCellConfigDedicated\n    initialDownlinkBWP\n     pdcch-Config -> setup\n"
                + "      pdcch-DMRS-ScramblingID : 1019\n";
        add(ds, 110, RECONFIG, badPkt);

        ParsedSignaling parsed = SignalingParser.parse(RECONFIG, badPkt);
        assertTrue(parsed.packetPciInvalid);
        assertNull(parsed.packetPci);
        assertEquals(Integer.valueOf(635424), parsed.packetFrequency);

        NetworkScanner scan = runScan(ds, "NR-SA", 300);
        ResultSnapshot snap = scan.result();
        assertNull("Invalid inter-freq PCI 65535 must NOT make current cell Ericsson", snap.nrVendor);
        assertFalse("Invalid inter-freq packet must NOT complete SA signaling", snap.hasSufficientNrSignaling("NR-SA"));
        assertFalse("Invalid inter-freq packet must NOT mark current cell truncated", snap.hasTruncatedNrSignaling);

        // Control A: valid PCI 11 on different frequency 635424 -> isolated to 635424/11, NOT 504990/11
        DataSource ds2 = new DataSource();
        ds2.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 1, 504990);
        ds2.add(0, "NR5G::Serving_Cell::NR_PCI", 1, 11);
        add(ds2, 100, "SIB1", sib(1));
        add(ds2, 110, RECONFIG, ER.replace("504990", "635424"));
        NetworkScanner scan2 = runScan(ds2, "NR-SA", 300);
        assertNull("Valid inter-freq 635424/11 must NOT contaminate serving 504990/11", scan2.result().nrVendor);
        assertFalse(scan2.result().hasSufficientNrSignaling("NR-SA"));

        // Control B: valid PCI 11 on matching carrier 504990 -> Ericsson + SA sufficient
        DataSource ds3 = new DataSource();
        ds3.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 1, 504990);
        ds3.add(0, "NR5G::Serving_Cell::NR_PCI", 1, 11);
        add(ds3, 100, "SIB1", sib(1));
        add(ds3, 110, RECONFIG, ER);
        NetworkScanner scan3 = runScan(ds3, "NR-SA", 300);
        assertEquals("爱立信", scan3.result().nrVendor);
        assertTrue(scan3.result().hasSufficientNrSignaling("NR-SA"));
    }

    @Test
    public void testLteInvalidPciInterFreqAndEarfcnZeroBoundary() throws Exception {
        String lteHwSib2 = "deltaFList-PUCCH {\n"
                + "  deltaF-PUCCH-Format1 deltaF0,\n  deltaF-PUCCH-Format1b deltaF3,\n"
                + "  deltaF-PUCCH-Format2 deltaF1,\n  deltaF-PUCCH-Format2a deltaF2,\n  deltaF-PUCCH-Format2b deltaF2\n}";

        // Current LTE 1850/100 receives 37900/65535 -> MUST NOT become Huawei
        DataSource ds = new DataSource();
        ds.add(0, "LTE::Serving_Cell::LTE_EARFCN_PCell_DL", 1, 1850);
        ds.add(0, "LTE::Serving_Cell::LTE_PCI_PCell", 1, 100);
        add(ds, 110, "System Information: sib2",
                "LTE RRC OTA Packet\n Physical Cell Id : 65535\n Frequency : 37900\n" + lteHwSib2);
        NetworkScanner scan = runScan(ds, "LTE", 300);
        assertNull(scan.result().lteVendor);

        // LTE EARFCN 0 and PCI 0 must be accepted as valid (NOT null/missing), while PCI 504 / -1 rejected
        DataSource dsZero = new DataSource();
        dsZero.add(0, "LTE::Serving_Cell::LTE_EARFCN_PCell_DL", 1, 0);
        dsZero.add(0, "LTE::Serving_Cell::LTE_PCI_PCell", 1, 0);
        add(dsZero, 110, "System Information: sib2",
                "LTE RRC OTA Packet\n Physical Cell Id : 0\n Frequency : 0\n" + lteHwSib2);
        NetworkScanner scanZero = runScan(dsZero, "LTE", 300);
        assertEquals("华为", scanZero.result().lteVendor);

        assertTrue(BandUtils.isValidLtePci(0));
        assertTrue(BandUtils.isValidLtePci(503));
        assertFalse(BandUtils.isValidLtePci(504));
        assertFalse(BandUtils.isValidLtePci(-1));
        assertFalse(BandUtils.isValidLtePci(65535));
        assertTrue(BandUtils.isValidLteEarfcn(0));

        assertTrue(BandUtils.isValidNrPci(0));
        assertTrue(BandUtils.isValidNrPci(1007));
        assertFalse(BandUtils.isValidNrPci(1008));
        assertFalse(BandUtils.isValidNrPci(-1));
        assertFalse(BandUtils.isValidNrPci(65535));
    }

    // -----------------------------------------------------------------------
    // 2. Conditional hoppingId matching vs neighbor fallback (Regression #3)
    // -----------------------------------------------------------------------

    @Test
    public void testHoppingIdMatchesOrIsolatesSafely() throws Exception {
        String erNoHdr = ER.replace(HEAD, "NR5G RRC OTA Packet\n");
        String hop11 = erNoHdr + "    uplinkConfig\n     initialUplinkBWP\n      pusch-Config -> setup\n"
                + "       pusch-PowerControl\n        hoppingId : 11\n";
        String hop22 = erNoHdr + "    uplinkConfig\n     initialUplinkBWP\n      pusch-Config -> setup\n"
                + "       pusch-PowerControl\n        hoppingId : 22\n";

        // Case A: msg 110 (no header freq/PCI, WITH hoppingId=11), camping starts 250, SIB1 at 260, cursor 300 -> Ericsson
        DataSource dsMatch = new DataSource();
        dsMatch.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 250, 504990);
        dsMatch.add(0, "NR5G::Serving_Cell::NR_PCI", 250, 11);
        add(dsMatch, 110, RECONFIG, hop11);
        add(dsMatch, 260, "SIB1", sib(1));
        NetworkScanner scanMatch = runScan(dsMatch, "NR-SA", 300);
        assertEquals("爱立信", scanMatch.result().nrVendor);
        assertTrue(scanMatch.result().hasSufficientNrSignaling("NR-SA"));

        // Case B: Control without hoppingId -> still works via bounded neighbor fallback
        DataSource dsNoHop = new DataSource();
        dsNoHop.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 250, 504990);
        dsNoHop.add(0, "NR5G::Serving_Cell::NR_PCI", 250, 11);
        add(dsNoHop, 110, RECONFIG, erNoHdr);
        add(dsNoHop, 260, "SIB1", sib(1));
        assertEquals("爱立信", runScan(dsNoHop, "NR-SA", 300).result().nrVendor);

        // Case C: Conflicting hoppingId=22 vs verified camp PCI=11 -> MUST isolate and NOT match Ericsson!
        DataSource dsConflict = new DataSource();
        dsConflict.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 250, 504990);
        dsConflict.add(0, "NR5G::Serving_Cell::NR_PCI", 250, 11);
        add(dsConflict, 110, RECONFIG, hop22);
        add(dsConflict, 260, "SIB1", sib(1));
        assertNull(runScan(dsConflict, "NR-SA", 300).result().nrVendor);

        // Case D: Two competing stations inside (110, 300] -> cannot uniquely attribute -> MUST stay null!
        DataSource dsTwoStations = new DataSource();
        dsTwoStations.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 200, 504990);
        dsTwoStations.add(0, "NR5G::Serving_Cell::NR_PCI", 200, 11);
        dsTwoStations.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 250, 504990);
        dsTwoStations.add(0, "NR5G::Serving_Cell::NR_PCI", 250, 22);
        add(dsTwoStations, 110, RECONFIG, hop11);
        add(dsTwoStations, 260, "SIB1", sib(1));
        assertNull(runScan(dsTwoStations, "NR-SA", 300).result().nrVendor);

        // Case E: hoppingId alone with zero DataSource frequency/PCI -> unattributed; later verified cell allows pending replay
        NetworkIdEngine pendingEng = new NetworkIdEngine();
        HostBindings host = new HostBindings(Header.class, DataSource.class, Property.class, Property.Iterator.class);
        CellReader emptyReader = new CellReader(host, new DataSource(), 0, 120);
        ParsedSignaling pHop = SignalingParser.parse(RECONFIG, hop11);
        pendingEng.ingest(pHop, emptyReader.forPacket(110L, pHop, null), 110L);
        assertNull(pendingEng.getResult(C).nrVendor);
        // Verified cell arrives at 150 within window -> pending hoppingId replays cleanly!
        pendingEng.ingest(SignalingParser.parse("SIB1", sib(1)), C, 150L);
        assertEquals("爱立信", pendingEng.getResult(C).nrVendor);
    }

    // -----------------------------------------------------------------------
    // 3. Cross-BWP & FR1/FR2 scope isolation (Regressions #4, #5, #6)
    // -----------------------------------------------------------------------

    @Test
    public void testBwpScopingPreventsStitchingAndCrossVeto() {
        // 1. Separate BWP f2=1 (bwp 1) & f3=3 (bwp 2) -> MUST NOT make Huawei
        NetworkIdEngine e1 = new NetworkIdEngine();
        e1.ingest(SignalingParser.parse(RECONFIG, RRC + "  spCellConfig\n   spCellConfigDedicated\n"
                + "    uplinkConfig\n     uplinkBWP-ToAddModList\n"
                + "      [0]\n       bwp-Id : 1\n       bwp-Dedicated\n        pucch-Config -> setup\n"
                + "         pucch-PowerControl\n          deltaF-PUCCH-f2 : 1\n"
                + "      [1]\n       bwp-Id : 2\n       bwp-Dedicated\n        pucch-Config -> setup\n"
                + "         pucch-PowerControl\n          deltaF-PUCCH-f3 : 3\n"), C, 100L);
        assertNull(e1.getResult(C).nrVendor);

        // 2. Initial BWP f2=1 & f3=3 + different BWP bwp-Id:1 f0=0 -> other BWP must NOT veto Huawei!
        NetworkIdEngine e2 = new NetworkIdEngine();
        e2.ingest(SignalingParser.parse(RECONFIG, RRC + "  spCellConfig\n   spCellConfigDedicated\n"
                + "    uplinkConfig\n     initialUplinkBWP\n      pucch-Config -> setup\n       pucch-PowerControl\n"
                + "        deltaF-PUCCH-f2 : 1\n        deltaF-PUCCH-f3 : 3\n"
                + "     uplinkBWP-ToAddModList\n      [0]\n       bwp-Id : 1\n       bwp-Dedicated\n"
                + "        pucch-Config -> setup\n         pucch-PowerControl\n          deltaF-PUCCH-f0 : 0\n"), C, 100L);
        assertEquals("华为", e2.getResult(C).nrVendor);

        // 3. Same BWP f0=0, f2=1, f3=3 -> tight rule rejects Huawei!
        NetworkIdEngine e3 = new NetworkIdEngine();
        e3.ingest(SignalingParser.parse(RECONFIG, RRC + "  spCellConfig\n   spCellConfigDedicated\n"
                + "    uplinkConfig\n     initialUplinkBWP\n      pucch-Config -> setup\n       pucch-PowerControl\n"
                + "        deltaF-PUCCH-f0 : 0\n        deltaF-PUCCH-f2 : 1\n        deltaF-PUCCH-f3 : 3\n"), C, 100L);
        assertNull(e3.getResult(C).nrVendor);

        // 4. Samsung PUCCH set 0 (10..17) in BWP 1 + set 1 (1..8) in BWP 2 -> MUST NOT combine!
        NetworkIdEngine e4 = new NetworkIdEngine();
        e4.ingest(SignalingParser.parse(RECONFIG, RRC + "  spCellConfig\n   spCellConfigDedicated\n"
                + "    uplinkConfig\n     uplinkBWP-ToAddModList\n"
                + "      [0]\n       bwp-Id : 1\n       bwp-Dedicated\n        pucch-Config -> setup\n"
                + "         resourceSetToAddModList\n          [0]\n           pucch-ResourceSetId : 0\n"
                + "           resourceList { 10, 11, 12, 13, 14, 15, 16, 17 }\n"
                + "      [1]\n       bwp-Id : 2\n       bwp-Dedicated\n        pucch-Config -> setup\n"
                + "         resourceSetToAddModList\n          [0]\n           pucch-ResourceSetId : 1\n"
                + "           resourceList { 1, 2, 3, 4, 5, 6, 7, 8 }\n"), C, 100L);
        assertNull(e4.getResult(C).nrVendor);
    }

    @Test
    public void testFr1VsFr2SamsungGatingAndContradiction() {
        String sam0009 = RRC + "  spCellConfig\n   spCellConfigDedicated\n    uplinkConfig\n     initialUplinkBWP\n"
                + "      pucch-Config -> setup\n       pucch-PowerControl\n"
                + "        deltaF-PUCCH-f0 : 0\n        deltaF-PUCCH-f1 : 0\n"
                + "        deltaF-PUCCH-f2 : 0\n        deltaF-PUCCH-f3 : 9\n";

        // FR1 (504990) must NEVER apply mmWave 0/0/0/9 or mention "毫米波"
        NetworkIdEngine eFr1 = new NetworkIdEngine();
        eFr1.ingest(SignalingParser.parse(RECONFIG, sam0009), C, 100L);
        ResultSnapshot sFr1 = eFr1.getResult(C);
        assertNull(sFr1.nrVendor);
        assertFalse(sFr1.nrEvidence.toString().contains("毫米波"));

        // FR2 mmWave (2054166 = n258) -> confirmed 三星
        NetworkIdEngine eFr2 = new NetworkIdEngine();
        CellContext mmCtx = new CellContext("46000", null, null, 2054166, 11);
        eFr2.ingest(SignalingParser.parse(RECONFIG, sam0009), mmCtx, 100L);
        assertEquals("三星", eFr2.getResult(mmCtx).nrVendor);

        // Unknown / contradictory band vs ARFCN -> disables FR-exclusive rules
        CellContext contradict = new CellContext("46000", null, null, 2054166, 11,
                null, null, 41, null, SignalingModels.AttributionStatus.EXACT, true, null);
        NetworkIdEngine eBad = new NetworkIdEngine();
        eBad.ingest(SignalingParser.parse(RECONFIG, sam0009), contradict, 100L);
        assertNull(eBad.getResult(contradict).nrVendor);
    }

    // -----------------------------------------------------------------------
    // 4. SCell DSS lifecycle: add, release, index reuse, partial release (Regression #7)
    // -----------------------------------------------------------------------

    @Test
    public void testScellDssReleaseAndIndexReuseIsolation() {
        NetworkIdEngine eng = new NetworkIdEngine();
        // Add SCell#1 (PCI 252, DSS setup, scram == 252 Samsung aux) and SCell#2 (PCI 301, DSS setup)
        eng.ingest(SignalingParser.parse(RECONFIG, RRC + "  sCellToAddModList\n"
                + "   [0]\n    sCellIndex : 1\n    sCellConfigCommon\n     physCellId : 252\n"
                + "    sCellConfigDedicated\n     lte-CRS-ToMatchAround -> setup\n"
                + "     pdcch-DMRS-ScramblingID : 252\n"
                + "   [1]\n    sCellIndex : 2\n    sCellConfigCommon\n     physCellId : 301\n"
                + "    sCellConfigDedicated\n     lte-CRS-ToMatchAround -> setup\n"), C, 100L);
        assertEquals("SCell(252), SCell(301)", eng.getResult(C).scellDss);

        // Release ONLY index 1 -> SCell(252) disappears, SCell(301) stays
        eng.ingest(SignalingParser.parse(RECONFIG, RRC + "  sCellToReleaseList\n   [0] : 1\n"), C, 110L);
        assertEquals("SCell(301)", eng.getResult(C).scellDss);

        // Reuse index 1 for PCI 410 without DSS -> must NOT inherit 252's DSS or scrambling ID!
        eng.ingest(SignalingParser.parse(RECONFIG, RRC + "  sCellToAddModList\n"
                + "   [0]\n    sCellIndex : 1\n    sCellConfigCommon\n     physCellId : 410\n"
                + "    sCellConfigDedicated\n     pdsch-Config -> setup\n      mcs-Table-r17 : qam1024\n"), C, 120L);
        assertEquals("SCell(301)", eng.getResult(C).scellDss);

        // Release index 2 -> no SCell DSS remaining
        eng.ingest(SignalingParser.parse(RECONFIG, RRC + "  sCellToReleaseList\n   [0] : 2\n"), C, 130L);
        assertNull(eng.getResult(C).scellDss);

        // Out-of-order old message for released index 1 (key 105 < release 110) must NOT resurrect SCell(252)
        eng.ingest(SignalingParser.parse(RECONFIG, RRC + "  sCellToAddModList\n"
                + "   [0]\n    sCellIndex : 1\n    sCellConfigCommon\n     physCellId : 252\n"
                + "    sCellConfigDedicated\n     lte-CRS-ToMatchAround -> setup\n"), C, 105L);
        assertNull(eng.getResult(C).scellDss);
    }

    // -----------------------------------------------------------------------
    // 5. All 8 1.2.4 Pre-Existing Bug Fixes
    // -----------------------------------------------------------------------

    @Test
    public void testHistoricDetailMustNotContaminateReusedPciBothZteVariants() throws Exception {
        for (String zteBody : new String[]{ZTE_NEW, ZTE_OLD}) {
            DataSource ds = new DataSource();
            ds.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 1, 504990);
            ds.add(0, "NR5G::Serving_Cell::NR_PCI", 1, 11);
            add(ds, 100, "SIB1", sib(1));
            add(ds, 110, RECONFIG, ER);
            add(ds, 200, "SIB1", sib(2));
            add(ds, 210, RECONFIG, zteBody);
            // Repeated SIB1 broadcast of Station 2 at 215 must NOT clear Station 2 ZTE config at 210
            add(ds, 215, "SIB1", sib(2));

            HostBindings host = new HostBindings(Header.class, DataSource.class, Property.class, Property.Iterator.class);
            CellReader reader = new CellReader(host, ds, 0, 300);
            NetworkScanner scan = new NetworkScanner(host);
            scan.update(reader, "NR-SA", 1000);
            scan.scan(reader, 1000, true, () -> true);
            assertEquals("中兴", scan.result().nrVendor);

            // Manually tapping old Station 1 message 110 must NOT overwrite Station 2
            assertTrue(scan.acceptDetail(reader, 110, ER));
            assertEquals("中兴", scan.result().nrVendor);
            assertFalse("Evidence must not fabricate RRC Setup", scan.result().nrEvidence.toString().contains("RRC Setup"));
        }
    }

    @Test
    public void testUplinkCompleteRejectedEvenOnManualAcceptDetail() throws Exception {
        DataSource ds = new DataSource();
        ds.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 1, 504990);
        ds.add(0, "NR5G::Serving_Cell::NR_PCI", 1, 11);
        add(ds, 100, "SIB1", sib(1) + "  p0-NominalWithGrant : -74\n");
        String ulComplete = HEAD + " Pdu Number : UL_DCCH\nul-dcch -> c1 -> rrcReconfigurationComplete\n rrc-TransactionIdentifier : 1\n";
        add(ds, 110, "UL_DCCH / RRCReconfigurationComplete", ulComplete);

        HostBindings host = new HostBindings(Header.class, DataSource.class, Property.class, Property.Iterator.class);
        CellReader reader = new CellReader(host, ds, 0, 300);
        NetworkScanner scan = new NetworkScanner(host);
        scan.update(reader, "NR-SA", 1000);
        scan.scan(reader, 1000, true, () -> true);
        assertFalse(scan.result().hasSufficientNrSignaling("NR-SA"));
        assertFalse(scan.acceptDetail(reader, 110, ulComplete));
        assertFalse("UL RRCReconfigurationComplete must never satisfy NR-SA",
                scan.result().hasSufficientNrSignaling("NR-SA"));
    }

    @Test
    public void testPausedDeepScanOver400AndNewMessageInsertion() throws Exception {
        // 1. 25 Paging after ZTE reconfig + pause after 16 steps + new message at 130 inserted while paused
        DataSource ds = new DataSource();
        ds.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 1, 504990);
        ds.add(0, "NR5G::Serving_Cell::NR_PCI", 1, 11);
        add(ds, 100, RECONFIG, ZTE_NEW);
        for (int i = 101; i <= 125; i++) add(ds, i, "Paging", "unused");
        HostBindings host = new HostBindings(Header.class, DataSource.class, Property.class, Property.Iterator.class);
        CellReader reader = new CellReader(host, ds, 0, 300);
        NetworkScanner scan = new NetworkScanner(host);
        scan.update(reader, "NR-SA", 1000);
        AtomicInteger steps = new AtomicInteger();
        assertFalse(scan.scan(reader, 1000, true, () -> true, () -> steps.incrementAndGet() > 16));

        // Insert new SIB1 at key 130 while paused -> BOTH 130 (new head) and 100 (resumed tail) must be ingested!
        add(ds, 130, "SIB1", sib(1));
        for (int i = 1; i <= 3; i++) scan.scan(reader, 1000 + i * 500, true, () -> true);
        assertEquals("中兴", scan.result().nrVendor);
        assertTrue(scan.result().hasSufficientNrSignaling("NR-SA"));

        // 2. Over 450 Paging messages with multiple pauses -> still finds oldest key 10
        DataSource bigDs = new DataSource();
        bigDs.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 1, 504990);
        bigDs.add(0, "NR5G::Serving_Cell::NR_PCI", 1, 11);
        add(bigDs, 10, RECONFIG, ZTE_NEW);
        for (int i = 11; i <= 470; i++) add(bigDs, i, "Paging", "unused");
        CellReader bigReader = new CellReader(host, bigDs, 0, 500);
        NetworkScanner bigScan = new NetworkScanner(host);
        bigScan.update(bigReader, "NR-SA", 1000);
        int loops = 0;
        while ((bigScan.incomplete() || bigScan.due(2000 + loops * 400L)) && loops < 10) {
            bigScan.scan(bigReader, 2000 + loops * 400L, true, () -> true, () -> false);
            loops++;
            if ("中兴".equals(bigScan.result().nrVendor)) break;
        }
        assertEquals("中兴", bigScan.result().nrVendor);

        // Idle follow-up scan must NOT repeatedly re-decode already processed key 10
        int decodedBeforeIdle = bigDs.decoded.size();
        bigScan.scan(bigReader, 9000L, false, () -> true);
        assertEquals(decodedBeforeIdle, bigDs.decoded.size());
    }

    @Test
    public void testPrimaryDssReleaseCrossSiteMbsfnAndDuplexMonotonicity() {
        NetworkIdEngine eng = new NetworkIdEngine();
        String crsPre = RRC + "  spCellConfig\n   spCellConfigDedicated\n    lte-CRS-ToMatchAround -> ";
        eng.ingest(SignalingParser.parse(RECONFIG, crsPre + "setup\n"), C, 100L);
        assertEquals("是", eng.getResult(C).dss);
        eng.ingest(SignalingParser.parse(RECONFIG, crsPre + "release\n"), C, 110L);
        assertNull(eng.getResult(C).dss);

        // Cross-site MBSFN (LTE 1850/270 vs NR 151600/10) must NOT upgrade 7.5kHz to confirmed "是"
        CellContext nr151 = new CellContext("46000", null, null, 151600, 10);
        CellContext lte270 = new CellContext("46000", 1850, 270, null, null);
        eng.ingest(SignalingParser.parse("SIB1", "servingCellConfigCommon\n  frequencyShift7p5khz : true\n"), nr151, 200L);
        eng.ingest(SignalingParser.parse("SIB2", "mbsfn-SubframeConfigList\n  MBSFN-SubframeConfig\n    radioframeAllocationPeriod : n4\n"), lte270, 100L);
        assertEquals("疑似", eng.getResult(nr151).dss);

        // Duplex monotonicity both directions + partial packet missing TDD doesn't mark FDD
        String tddMsg = "tdd-UL-DL-ConfigurationCommon\n  referenceSubcarrierSpacing : kHz30\n  pattern1\n"
                + "    dl-UL-TransmissionPeriodicity : ms5\n    nrofDownlinkSlots : 7\n    nrofDownlinkSymbols : 6\n"
                + "    nrofUplinkSlots : 2\n    nrofUplinkSymbols : 4\n";
        String fddMsg = "servingCellConfigCommon\n downlinkConfigCommon\n  frequencyInfoDL\n uplinkConfigCommon\n  initialUplinkBWP\n";

        NetworkIdEngine d1 = new NetworkIdEngine();
        d1.ingest(SignalingParser.parse("SIB1", tddMsg), C, 100L);
        d1.ingest(SignalingParser.parse("SIB1", fddMsg), C, 200L);
        assertTrue(d1.getResult(C).explicitFdd);
        d1.ingest(SignalingParser.parse("SIB1", tddMsg), C, 100L);
        assertNull("Old TDD reread must NOT overwrite newer FDD", d1.getResult(C).tddSlot);

        NetworkIdEngine d2 = new NetworkIdEngine();
        d2.ingest(SignalingParser.parse("SIB1", fddMsg), C, 100L);
        d2.ingest(SignalingParser.parse("SIB1", tddMsg), C, 200L);
        assertEquals("8:2", d2.getResult(C).tddSlot);
        d2.ingest(SignalingParser.parse("SIB1", fddMsg), C, 100L);
        assertEquals("Old FDD reread must NOT overwrite newer TDD", "8:2", d2.getResult(C).tddSlot);

        ParsedSignaling partial = SignalingParser.parse("SIB1", "servingCellConfigCommon\n  p0-nominal : -100\n");
        assertFalse("Partial config missing DL/UL structure must not imply FDD", partial.explicitFdd);
    }

    @Test
    public void testComplete20LineAcceptedAndFullReDecodeClearsTruncation() throws Exception {
        // 20-line trailing-newline complete NR SIB1 MUST NOT be permanently rejected on full read (maxLines=0)
        StringBuilder complete20 = new StringBuilder();
        complete20.append("NR5G RRC OTA Packet\n");
        complete20.append(" Physical Cell Id : 11\n");
        complete20.append(" Frequency : 504990\n");
        complete20.append(" Pdu Number : BCCH_DL_SCH\n");
        complete20.append("bcch-dl-sch -> c1 -> systemInformationBlockType1\n");
        complete20.append(" cellAccessRelatedInfo\n");
        complete20.append("  plmn-IdentityInfoList\n");
        complete20.append("   [0]\n");
        complete20.append("    plmn-IdentityList\n");
        complete20.append("     [0]\n");
        complete20.append("      mcc\n");
        complete20.append("       [0] : 4\n");
        complete20.append("       [1] : 6\n");
        complete20.append("       [2] : 0\n");
        complete20.append("      mnc\n");
        complete20.append("       [0] : 0\n");
        complete20.append("       [1] : 0\n");
        complete20.append(" servingCellConfigCommon\n");
        complete20.append("  p0-nominal : -76\n");
        complete20.append("  p0-NominalWithGrant : -96\n"); // line 20 with trailing \n
        assertTrue(NetworkScanner.isNsgLineCapped(complete20.toString()));
        ParsedSignaling ps = SignalingParser.parse("SIB1", complete20.toString());
        assertTrue("Preview request (maxLines=20) treats 20 lines as preview cap",
                NetworkScanner.isTruncatedDetail(complete20.toString(), ps, 20));
        assertFalse("Full request (maxLines=0) accepts structurally complete 20-line SIB1",
                NetworkScanner.isTruncatedDetail(complete20.toString(), ps, 0));

        // Truncated packet at key 100 replaced by full re-decode at SAME key 100 -> clears truncated flag!
        DataSource ds = new DataSource();
        ds.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 1, 504990);
        ds.add(0, "NR5G::Serving_Cell::NR_PCI", 1, 11);
        add(ds, 100, "SIB1", "NR5G RRC OTA Packet\n Physical Cell Id : 11\n Frequency : 504990\n[truncated]\n");
        add(ds, 110, RECONFIG, ZTE_NEW);
        HostBindings host = new HostBindings(Header.class, DataSource.class, Property.class, Property.Iterator.class);
        CellReader reader = new CellReader(host, ds, 0, 200);
        NetworkScanner scan = new NetworkScanner(host);
        scan.update(reader, "NR-SA", 1000);
        scan.scan(reader, 1000, true, () -> true);
        assertTrue(scan.result().hasTruncatedNrSignaling);
        assertEquals(CompletenessState.TRUNCATED, scan.result().completenessState);

        // Full re-decode for key 100 arrives manually
        assertTrue(scan.acceptDetail(reader, 100, complete20.toString(), 0));
        assertFalse(scan.result().hasTruncatedNrSignaling);
        assertTrue(scan.result().hasSufficientNrSignaling("NR-SA"));
        assertEquals("中兴", scan.result().nrVendor);
    }

    @Test
    public void testClockSkewReplayInference() {
        long wall0 = 1_700_000_000_000L;
        // 1. 2-minute system clock skew where log timestamp advances 1:1 with wall time -> NOT replay!
        long skewedLog0 = wall0 - 120_000L;
        assertFalse(NetworkIdHook.inferReplayFromTimestamps(wall0 + 10_000L, skewedLog0 + 10_000L, wall0, skewedLog0));

        // 2. 10-minute old log where timestamp is frozen (doesn't advance after 5s) -> replay!
        long oldLog = wall0 - 600_000L;
        assertTrue(NetworkIdHook.inferReplayFromTimestamps(wall0 + 10_000L, oldLog, wall0, oldLog));

        // 3. >24h old log -> immediate replay!
        assertTrue(NetworkIdHook.inferReplayFromTimestamps(wall0, wall0 - 90_000_000L, wall0, wall0 - 90_000_000L));
    }
}
