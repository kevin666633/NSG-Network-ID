package com.nsgmod.networkid;

import android.view.View;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** JVM fixtures for host signatures and time-indexed NSG properties. No JNI calls. */
public class HostBindingsTest {
    public static class Header {
        public View getView() { return null; }
        public void c(DataSource ds, long time, short module, Object event) {}
        public static void b(DataSource ds, long time, short module, Object event) {}
        public void other(DataSource ds, long time, int module, String event) {}
    }

    public static class FragmentBase {
        private View root;
        static View unrelated;
    }

    public static class RenamedHeader extends FragmentBase {
        private void x7(DataSource ds, long time, int module, Object event) {}
    }

    public static class AmbiguousHeader extends FragmentBase {
        public View secondRoot;
        public void b(DataSource ds, long time, short module, Object event) {}
        public void x(DataSource ds, long time, int module, Object event) {}
    }

    public static class Radio {
        public void r(long time, DataSource ds, short module) {}
        @Override public String toString() { return "LTE"; }
    }

    public static class Workspace {
        static Workspace selected;
        static Radio unrelated;
        private Radio mode;
        private DataSource source;
    }

    public static class AmbiguousWorkspace {
        Radio first, second;
    }

    @Test public void updateIsResolvedBySignatureNotName() throws Exception {
        assertEquals("c", HostBindings.findUpdate(Header.class, DataSource.class).getName());
        assertEquals("x7", HostBindings.findUpdate(RenamedHeader.class, DataSource.class).getName());
        assertThrows(NoSuchMethodException.class,
                () -> HostBindings.findUpdate(Header.class, Object.class));
        assertThrows(NoSuchMethodException.class,
                () -> HostBindings.findUpdate(AmbiguousHeader.class, DataSource.class));
    }

    @Test public void inheritedViewMustBeUniqueWhenGetterIsMissing() throws Exception {
        assertEquals("root", HostBindings.uniqueField(RenamedHeader.class, View.class, false).getName());
        assertNull(HostBindings.uniqueField(AmbiguousHeader.class, View.class, false));
        HostBindings host = new HostBindings(RenamedHeader.class, DataSource.class,
                Property.class, Property.Iterator.class);
        assertNull(host.rootView(new RenamedHeader()));
    }

    @Test public void workspaceUsesOnlyUnambiguousFields() {
        assertEquals("selected", HostBindings.uniqueField(Workspace.class, Workspace.class, true).getName());
        assertEquals("source", HostBindings.uniqueField(Workspace.class, DataSource.class, false).getName());
        assertEquals("mode", HostBindings.findRadio(Workspace.class, DataSource.class).getName());
        assertNull(HostBindings.findRadio(AmbiguousWorkspace.class, DataSource.class));
        assertNull(HostBindings.findRadio(Workspace.class, Object.class));
    }

    public static class Property {
        final TreeMap<Long, Object> samples = new TreeMap<>();

        public static class Iterator {
            private final Property property;
            private Long current;

            public Iterator(Property property) { this.property = property; }
            public void reverse(long time) { current = property.samples.floorKey(time); }
            public void prev() { current = property.samples.lowerKey(current); }
            public boolean end() { return current == null; }
            public long key() { return current; }
            public Object value() { return property.samples.get(current); }
        }
    }

    public static class DataSource {
        final Map<String, Property> properties = new HashMap<>();
        final Map<Long, String> details = new HashMap<>();
        final List<Long> decoded = new ArrayList<>();
        final Set<Integer> slotsRead = new HashSet<>();
        final AtomicInteger activePrints = new AtomicInteger();
        volatile boolean concurrentPrint;
        volatile long printDelayMs;

        void add(int module, String name, long time, Object value) {
            properties.computeIfAbsent(module + ":" + name, k -> new Property()).samples.put(time, value);
        }

        public Property getProperty(String name, int module) {
            slotsRead.add(module >> 4);
            return properties.get(module + ":" + name);
        }

        public String printDetail(long key, int format) {
            if (activePrints.incrementAndGet() > 1) concurrentPrint = true;
            try {
                if (printDelayMs > 0) {
                    try {
                        Thread.sleep(printDelayMs);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                synchronized (decoded) {
                    decoded.add(key);
                }
                return details.get(key);
            } finally {
                activePrints.decrementAndGet();
            }
        }
    }

    private static final String TITLE = "Common::Message::Message_Title";
    private static final String SIB2 = "System Information: sib2,sib3";
    private static final String LTE = "deltaFList-PUCCH {\n"
            + "  deltaF-PUCCH-Format1 deltaF0,\n"
            + "  deltaF-PUCCH-Format1b deltaF3,\n"
            + "  deltaF-PUCCH-Format2 deltaF1,\n"
            + "  deltaF-PUCCH-Format2a deltaF2,\n"
            + "  deltaF-PUCCH-Format2b deltaF2\n}";
    private static final String NR = "servingCellConfigCommon\n"
            + "  p0-nominal : -76\n  p0-NominalWithGrant : -96\n"
            + "  msg1-FrequencyStart : 2\n  ranac : 1\n";

    private static HostBindings bindings() throws ReflectiveOperationException {
        return new HostBindings(Header.class, DataSource.class, Property.class, Property.Iterator.class);
    }

    private static DataSource lteSource() {
        DataSource ds = new DataSource();
        ds.add(0, "Common::Radio::Radio_Technology_Mode", 1, 256);
        ds.add(0, "LTE::Serving_Cell::GUTI_MCC", 1, 460);
        ds.add(0, "LTE::Serving_Cell::GUTI_MNC", 1, 0);
        ds.add(0, "LTE::Serving_Cell::LTE_EARFCN_PCell_DL", 1, 1850);
        ds.add(0, "LTE::Serving_Cell::LTE_PCI_PCell", 1, 100);
        ds.add(0, TITLE, 100, SIB2);
        ds.details.put(100L, LTE);
        return ds;
    }

    @Test public void automaticScanFiltersPagingAndHonorsReplayCursor() throws Exception {
        HostBindings host = bindings();
        DataSource ds = lteSource();
        ds.add(0, TITLE, 80, "Paging");
        CellReader before = new CellReader(host, ds, 0, 99);
        NetworkScanner scanner = new NetworkScanner(host);
        scanner.update(before, "", 1000);
        assertEquals("LTE", scanner.rat());
        assertEquals("46000", before.header(scanner.rat()).plmn);
        scanner.scan(before, 1000, true, () -> true);
        assertTrue(ds.decoded.isEmpty());
        assertNull(scanner.result().lteVendor);
        assertFalse(scanner.acceptDetail(before, 100, LTE));

        CellReader atPacket = new CellReader(host, ds, 0, 100);
        scanner.update(atPacket, "", 2000);
        scanner.scan(atPacket, 2000, false, () -> true);
        assertEquals("华为", scanner.result().lteVendor);
        scanner.scan(atPacket, 3000, true, () -> true);
        assertEquals(List.of(100L), ds.decoded);
    }

    @Test public void capturedDetailMustMatchExactKeyAndAvoidsRedecoding() throws Exception {
        HostBindings host = bindings();
        DataSource ds = lteSource();
        CellReader reader = new CellReader(host, ds, 0, 120);
        NetworkScanner scanner = new NetworkScanner(host);
        scanner.update(reader, "LTE", 1000);
        // reverse(101) would return key 100. The detail still belongs to another message.
        assertFalse(scanner.acceptDetail(reader, 101, LTE));
        assertFalse(scanner.acceptDetail(reader, 100, "truncated"));
        assertNull(scanner.result().lteVendor);
        assertTrue(scanner.acceptDetail(reader, 100, LTE));
        assertEquals("华为", scanner.result().lteVendor);
        scanner.scan(reader, 1500, true, () -> true);
        assertTrue(ds.decoded.isEmpty());
    }

    @Test public void alternateModulesStayWithinSelectedSim() throws Exception {
        HostBindings host = bindings();
        DataSource ds = lteSource();
        NetworkScanner first = new NetworkScanner(host);
        CellReader sim1 = new CellReader(host, ds, 0, 120);
        first.update(sim1, "", 1000);
        first.scan(sim1, 1000, true, () -> true);
        assertEquals("华为", first.result().lteVendor);
        ds.slotsRead.clear();
        ds.decoded.clear();

        // The second SIM is on module 0x12. Its data lives on sibling modules 0x10 and 0x11.
        CellReader sim2 = new CellReader(host, ds, 0x12, 120);
        NetworkScanner second = new NetworkScanner(host);
        second.update(sim2, "", 2000);
        second.scan(sim2, 2000, true, () -> true);
        assertFalse(second.acceptDetail(sim2, 100, LTE));
        assertTrue(ds.decoded.isEmpty());
        assertNull(sim2.header("LTE").plmn);
        ds.add(0x10, "Common::Radio::Radio_Technology_Mode", 1, 4096);
        ds.add(0x10, "NR5G::Cell_Measurements::NR_Cells_ARFCN", 1, new int[]{627264});
        ds.add(0x10, "NR5G::Serving_Cell::NR_PCI", 1, 11);
        ds.add(0x11, TITLE, 110, "SIB1");
        ds.details.put(110L, NR);
        second.update(sim2, "", 3000);
        assertEquals("NR-SA", second.rat());
        assertEquals(Integer.valueOf(627264), sim2.header(second.rat()).nrArfcn);
        second.scan(sim2, 3000, true, () -> true);
        assertEquals("中兴", second.result().nrVendor);
        assertNull(second.result().lteVendor);
        assertEquals(List.of(110L), ds.decoded);
        assertEquals(Set.of(1), ds.slotsRead);
    }

    @Test public void printDetailCallsAreSerializedAcrossThreads() throws Exception {
        HostBindings host = bindings();
        DataSource ds = lteSource();
        ds.printDelayMs = 15;
        int threads = 4;
        Thread[] workers = new Thread[threads];
        Throwable[] error = new Throwable[1];
        for (int i = 0; i < threads; i++) {
            workers[i] = new Thread(() -> {
                try {
                    assertEquals(LTE, host.printDetail(ds, 100L, 0));
                } catch (Throwable t) {
                    error[0] = t;
                }
            });
            workers[i].start();
        }
        for (Thread w : workers) w.join();
        assertNull(error[0]);
        assertFalse(ds.concurrentPrint);
        assertEquals(threads, ds.decoded.size());
    }

    @Test public void scanYieldsWhenHostPrintIsPendingAndResumes() throws Exception {
        HostBindings host = bindings();
        DataSource ds = lteSource();
        ds.add(0, TITLE, 110, "RRCSetup");
        ds.details.put(110L, "rrcSetup-r15 {\n  radioBearerConfig {\n  }\n}");
        CellReader reader = new CellReader(host, ds, 0, 120);
        NetworkScanner scanner = new NetworkScanner(host);
        scanner.update(reader, "LTE", 1000);

        boolean completed = scanner.scan(reader, 1000, true, () -> true, () -> !ds.decoded.isEmpty());
        assertFalse(completed);
        assertEquals(1, ds.decoded.size());
        assertTrue(scanner.due(1000));

        assertTrue(scanner.scan(reader, 1200, false, () -> true, () -> false));
        assertEquals(2, ds.decoded.size());
        assertEquals("华为", scanner.result().lteVendor);
    }

    @Test public void testFlightGateAndMinScanKey() throws Exception {
        FlightGate gate = new FlightGate();

        // Before airplane toggle on live NR-SA -> WAIT_AIRPLANE, hides vendor
        FlightGate.Decision d0 = gate.evaluate("NR-SA", "NR:627264:209", false, 1000L);
        assertEquals(FlightGate.State.WAIT_AIRPLANE, d0.state);
        assertTrue(d0.hideNrVendor(true));
        assertEquals("请开关飞行模式", d0.placeholder(true));
        assertNull(d0.vendorSuffix());

        // Toggle airplane mode ON -> AIRPLANE_ON
        assertTrue(gate.onAirplaneMode(true, 1000L));
        assertFalse(gate.onAirplaneMode(true, 1100L));
        FlightGate.Decision dOn = gate.evaluate("NR-SA", null, false, 1200L);
        assertEquals(FlightGate.State.AIRPLANE_ON, dOn.state);
        assertEquals("飞行中,请关闭", dOn.placeholder(true));

        // Toggle airplane mode OFF -> WAIT_CAMP while nrCellKey == null
        assertFalse(gate.onAirplaneMode(false, 2000L));
        FlightGate.Decision dWait = gate.evaluate("NR-SA", null, false, 2200L);
        assertEquals(FlightGate.State.WAIT_CAMP, dWait.state);
        assertEquals("等待5G入网", dWait.placeholder(true));

        // Camp on NR:627264:209 at t=3000 -> COLLECTING 10s (provisional vendor + evidence shown)
        FlightGate.Decision dc1 = gate.evaluate("NR-SA", "NR:627264:209", false, 3000L);
        assertEquals(FlightGate.State.COLLECTING, dc1.state);
        assertEquals(10, dc1.remainingSeconds);
        assertFalse(dc1.hideNrVendor(true));
        assertTrue(dc1.hideNrVendor(false));
        assertEquals("采集中", dc1.placeholder(true));
        assertEquals("采集中", dc1.placeholder(false));
        assertEquals("(10s后确认)", dc1.vendorSuffix());
        String collectVendorNote = dc1.detailNote(true, true);
        assertNotNull(collectVendorNote);
        assertTrue(collectVendorNote.contains("10 秒后确认"));
        assertFalse(collectVendorNote.contains("RRC重配"));
        String collectWaitNote = dc1.detailNote(false, true);
        assertNotNull(collectWaitNote);
        assertTrue(collectWaitNote.contains("10 秒后确认"));
        assertFalse(collectWaitNote.contains("RRC重配"));

        NetworkIdEngine.ResultSnapshot provisional = new NetworkIdEngine.ResultSnapshot(
                "华为", "华为", null, null, null, null, null, null, null, null);
        provisional.nrEvidence.add("p0-nominal=-100");
        provisional.nrReconfigCount = 2;
        assertEquals("设备方:华为",
                provisional.formatCompactSummary("NR-SA", dc1.hideNrVendor(true), dc1.placeholder(true)));
        assertEquals("设备方:华为",
                provisional.formatCompactSummary("NR-NSA", dc1.hideNrVendor(true), dc1.placeholder(true)));
        List<String> provisionalDetails = provisional.formatDetailLines(
                "NR-SA", dc1.hideNrVendor(true), dc1.placeholder(true), collectVendorNote, dc1.vendorSuffix());
        assertTrue(provisionalDetails.contains("5G设备商：华为(10s后确认)"));
        assertTrue(provisionalDetails.contains(collectVendorNote));
        assertTrue(provisionalDetails.contains("5G识别依据："));
        assertTrue(provisionalDetails.contains(" · p0-nominal=-100"));
        for (String line : provisionalDetails) {
            assertFalse(line.contains("RRC重配"));
        }

        // During COLLECTING with incomplete signaling -> hides vendor & evidence, keeps TDD
        NetworkIdEngine.ResultSnapshot collectIncomplete = new NetworkIdEngine.ResultSnapshot(
                null, "华为", "8:2", null, null, null, null, null, null, null);
        collectIncomplete.nrEvidence.add("p0-WithGrant=-74");
        assertEquals("设备方:采集中  tdd配比:8:2",
                collectIncomplete.formatCompactSummary("NR-SA", dc1.hideNrVendor(false), dc1.placeholder(false)));
        String collectIncompleteNote = dc1.detailNote(true, false);
        assertEquals("正在采集飞行后信令，10 秒后确认。", collectIncompleteNote);
        List<String> collectIncompleteDetails = collectIncomplete.formatDetailLines(
                "NR-SA", dc1.hideNrVendor(false), dc1.placeholder(false), collectIncompleteNote, dc1.vendorSuffix());
        assertTrue(collectIncompleteDetails.contains("5G设备商：采集中"));
        assertTrue(collectIncompleteDetails.contains(collectIncompleteNote));
        for (String line : collectIncompleteDetails) {
            assertFalse(line.contains("华为"));
            assertFalse(line.contains("5G识别依据："));
        }

        NetworkIdEngine.ResultSnapshot collectingNoVendor = new NetworkIdEngine.ResultSnapshot(
                null, null, null, null, null, null, null, null, null, null);
        assertEquals("设备方:采集中",
                collectingNoVendor.formatCompactSummary("NR-SA", dc1.hideNrVendor(true), dc1.placeholder(true)));
        List<String> collectingNoVendorDetails = collectingNoVendor.formatDetailLines(
                "NR-SA", dc1.hideNrVendor(true), dc1.placeholder(true), collectWaitNote, dc1.vendorSuffix());
        assertTrue(collectingNoVendorDetails.contains("5G设备商：采集中"));
        assertTrue(collectingNoVendorDetails.contains(collectWaitNote));
        assertFalse(collectingNoVendorDetails.contains("5G识别依据："));

        // Mid-window at t=8000 -> COLLECTING 5s
        FlightGate.Decision dc2 = gate.evaluate("NR-SA", "NR:627264:209", false, 8000L);
        assertEquals(FlightGate.State.COLLECTING, dc2.state);
        assertEquals(5, dc2.remainingSeconds);

        // Bounce to NR:504990:100 during collection -> restarts 10s window
        FlightGate.Decision dcBounce = gate.evaluate("NR-SA", "NR:504990:100", false, 9000L);
        assertEquals(FlightGate.State.COLLECTING, dcBounce.state);
        assertEquals(10, dcBounce.remainingSeconds);

        // At t=19000 (10s after bounce) -> READY
        FlightGate.Decision dReady = gate.evaluate("NR-SA", "NR:504990:100", false, 19000L);
        assertEquals(FlightGate.State.READY, dReady.state);
        assertFalse(dReady.hideNrVendor(true));
        assertTrue(dReady.hideNrVendor(false));
        assertEquals("未识别", dReady.placeholder(true));
        assertEquals("信令不全", dReady.placeholder(false));
        assertNull(dReady.vendorSuffix());
        assertNull(dReady.detailNote(true, true));
        assertNotNull(dReady.detailNote(false, true));

        // READY with incomplete signaling -> "信令不全" + keeps TDD/sharing, hides vendor & evidence
        NetworkIdEngine.ResultSnapshot readyIncomplete = new NetworkIdEngine.ResultSnapshot(
                null, "爱立信", "8:2", null, null, null, null, null, null, null);
        readyIncomplete.shared = "是";
        readyIncomplete.nrEvidence.add("PDCCH扰码=PCI+1008 (1019)");
        assertEquals("设备方:信令不全  tdd配比:8:2  是否共享:是",
                readyIncomplete.formatCompactSummary("NR-SA", dReady.hideNrVendor(false), dReady.placeholder(false)));
        String readyIncompleteNote = dReady.detailNote(true, false);
        assertNotNull(readyIncompleteNote);
        assertTrue(readyIncompleteNote.contains("信令不全"));
        assertTrue(readyIncompleteNote.contains("请重新开关飞行模式"));
        List<String> readyIncompleteDetails = readyIncomplete.formatDetailLines(
                "NR-SA", dReady.hideNrVendor(false), dReady.placeholder(false), readyIncompleteNote, dReady.vendorSuffix());
        assertTrue(readyIncompleteDetails.contains("5G设备商：信令不全"));
        assertTrue(readyIncompleteDetails.contains(readyIncompleteNote));
        assertTrue(readyIncompleteDetails.contains("是否共享：是"));
        for (String line : readyIncompleteDetails) {
            assertFalse(line.contains("爱立信"));
            assertFalse(line.contains("5G识别依据："));
        }

        // Moving to a brand-new NR cell after READY -> SWITCHED (uses existing signaling + details warning)
        FlightGate.Decision dNew = gate.evaluate("NR-SA", "NR:504990:200", false, 20000L);
        assertEquals(FlightGate.State.SWITCHED, dNew.state);
        assertFalse(dNew.hideNrVendor(true));
        assertFalse(dNew.hideNrVendor(false));
        assertNull(dNew.vendorSuffix());
        String switchedNote = dNew.detailNote(true, true);
        assertNotNull(switchedNote);
        assertTrue(switchedNote.contains("不一定准确"));
        assertTrue(switchedNote.contains("请重新开关飞行模式"));

        NetworkIdEngine.ResultSnapshot withVendor = new NetworkIdEngine.ResultSnapshot(
                null, "华为", null, null, null, null, null, null, null, null);
        assertEquals("设备方:华为", withVendor.formatCompactSummary("NR-SA", dNew.hideNrVendor(true), dNew.placeholder(true)));
        List<String> switchedDetails = withVendor.formatDetailLines(
                "NR-SA", dNew.hideNrVendor(true), dNew.placeholder(true), switchedNote);
        assertTrue(switchedDetails.contains("5G设备商：华为"));
        assertTrue(switchedDetails.contains(switchedNote));

        NetworkIdEngine.ResultSnapshot noVendor = new NetworkIdEngine.ResultSnapshot(
                null, null, null, null, null, null, null, null, null, null);
        assertEquals("设备方:请开关飞行模式", noVendor.formatCompactSummary("NR-SA", dNew.hideNrVendor(true), dNew.placeholder(true)));

        // Returning to ready cell -> READY without warning; after gate.reset() -> WAIT_AIRPLANE
        FlightGate.Decision dBack = gate.evaluate("NR-SA", "NR:504990:100", false, 20500L);
        assertEquals(FlightGate.State.READY, dBack.state);
        assertNull(dBack.detailNote(true, true));

        gate.reset();
        assertEquals(FlightGate.State.WAIT_AIRPLANE, gate.evaluate("NR-SA", "NR:504990:200", false, 20600L).state);

        // LTE and log replay bypass the gate
        assertEquals(FlightGate.State.BYPASS, gate.evaluate("LTE", null, false, 21000L).state);
        FlightGate.Decision dReplay = gate.evaluate("NR-SA", "NR:504990:200", true, 21000L);
        assertEquals(FlightGate.State.BYPASS, dReplay.state);
        assertFalse(dReplay.hideNrVendor(false));

        // Verify NetworkScanner.resetForFlight(minKey) ignores pre-flight key <= 100 and ingests key == 110
        HostBindings host = bindings();
        DataSource ds = new DataSource();
        ds.add(0, "Common::Radio::Radio_Technology_Mode", 1, 4096);
        ds.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 1, 504990);
        ds.add(0, "NR5G::Serving_Cell::NR_PCI", 1, 11);
        ds.add(0, TITLE, 100, "SIB1");
        ds.details.put(100L, NR); // pre-flight
        ds.add(0, TITLE, 110, "RRCReconfiguration");
        ds.details.put(110L, "dl-dcch -> c1 -> rrcReconfiguration\n  pdcch-DMRS-ScramblingID : 1019\n");

        NetworkScanner scanner = new NetworkScanner(host);
        CellReader rPre = new CellReader(host, ds, 0, 105);
        scanner.update(rPre, "", 1000L);
        scanner.resetForFlight(100L);
        CellReader rPost = new CellReader(host, ds, 0, 120);
        scanner.update(rPost, "", 2000L);
        scanner.scan(rPost, 2000L, true, () -> true);
        assertEquals("爱立信", scanner.result().nrVendor);
        assertEquals(List.of(110L), ds.decoded);

        // Verify n41 SSB 504990 vs center ARFCN 513000 (diff=8010 <= 10500) keeps SSB ARFCN
        SignalingParser.ParsedSignaling n41Pkt = SignalingParser.parse("RRCReconfiguration",
                "NR5G RRC OTA Packet\n Physical Cell Id : 11\n Frequency : 513000\n"
                        + "dl-dcch -> c1 -> rrcReconfiguration\n pdcch-DMRS-ScramblingID : 1019\n");
        NetworkIdEngine.CellContext mergedCtx = rPost.forPacket(110L, n41Pkt, rPost.header("NR-SA"));
        assertEquals(Integer.valueOf(504990), mergedCtx.nrArfcn);
    }

    @Test public void testTruncatedAndLineCappedScannerAndFlightGate() throws Exception {
        // 1. Exact 20-line trailing-newline detection
        StringBuilder sb20 = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            sb20.append("line ").append(i).append(" : val\n");
        }
        assertTrue(NetworkScanner.isNsgLineCapped(sb20.toString()));
        assertFalse(NetworkScanner.isNsgLineCapped(sb20.toString().trim())); // no trailing \n
        assertFalse(NetworkScanner.isNsgLineCapped(sb20.toString() + "line 20 : val\n")); // 21 lines

        StringBuilder sb19 = new StringBuilder();
        for (int i = 0; i < 19; i++) {
            sb19.append("line ").append(i).append(" : val\n");
        }
        assertFalse(NetworkScanner.isNsgLineCapped(sb19.toString()));

        // 2. NetworkScanner rejects 20-line capped SIB1 and RRCSetup
        String cappedSib1 =
                "NR5G RRC OTA Packet\n"
                        + " Version : 28\n"
                        + " NR RRC Release : 18.2.0\n"
                        + " Physical Cell Id : 11\n"
                        + " NR Global Cell Identity : 0x064f000a0e437003\n"
                        + " Frequency : 504990\n"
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
                        + "       [0] : 0\n";
        assertTrue(NetworkScanner.isNsgLineCapped(cappedSib1));

        String cappedRrcSetup =
                "NR5G RRC OTA Packet\n"
                        + " Version : 28\n"
                        + " NR RRC Release : 18.2.0\n"
                        + " Physical Cell Id : 11\n"
                        + " NR Global Cell Identity : 0x064f000a0e437003\n"
                        + " Frequency : 504990\n"
                        + " Sfn : 393257\n"
                        + " Pdu Number : DL_CCCH\n"
                        + "dl-ccch -> c1 -> rrcSetup\n"
                        + " rrc-TransactionIdentifier : 0\n"
                        + " criticalExtensions -> rrcSetup\n"
                        + "  radioBearerConfig\n"
                        + "   srb-ToAddModList\n"
                        + "    [0]\n"
                        + "     srb-Identity : 1\n"
                        + "  masterCellGroup\n"
                        + "   cellGroupId : 0\n"
                        + "   rlc-BearerToAddModList\n"
                        + "    [0]\n"
                        + "     logicalChannelIdentity : 1\n";
        assertTrue(NetworkScanner.isNsgLineCapped(cappedRrcSetup));

        HostBindings host = bindings();
        DataSource ds = new DataSource();
        ds.add(0, "Common::Radio::Radio_Technology_Mode", 1, 4096);
        ds.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", 1, 504990);
        ds.add(0, "NR5G::Serving_Cell::NR_PCI", 1, 11);
        ds.add(0, TITLE, 100, "SIB1");
        ds.details.put(100L, cappedSib1);
        ds.add(0, TITLE, 101, "RRCSetup");
        ds.details.put(101L, cappedRrcSetup);

        NetworkScanner scanner = new NetworkScanner(host);
        CellReader reader = new CellReader(host, ds, 0, 105);
        scanner.update(reader, "", 1000L);
        scanner.scan(reader, 1000L, true, () -> true);
        NetworkIdEngine.ResultSnapshot snap = scanner.result();
        assertNull(snap.nrVendor);
        assertFalse(snap.hasSufficientNrSignaling("NR-SA"));
        assertTrue(snap.hasTruncatedNrSignaling);

        // 3. Structural OTA truncation (15-line SIB1 missing servingCellConfigCommon, RRCSetup missing masterCellGroup)
        String shortOtaSib1 =
                "NR5G RRC OTA Packet\n"
                        + " Physical Cell Id : 11\n"
                        + " Pdu Number : BCCH_DL_SCH\n"
                        + "bcch-dl-sch -> c1 -> systemInformationBlockType1\n"
                        + " cellAccessRelatedInfo\n"
                        + "  plmn-IdentityInfoList\n"
                        + "   [0]\n"
                        + "    cellIdentity : '0001'B\n";
        assertTrue(NetworkScanner.isNsgOtaStructurallyTruncated(shortOtaSib1,
                SignalingParser.parse("SIB1", shortOtaSib1)));

        String shortOtaSetup =
                "NR5G RRC OTA Packet\n"
                        + " Physical Cell Id : 11\n"
                        + " Pdu Number : DL_CCCH\n"
                        + "dl-ccch -> c1 -> rrcSetup\n"
                        + " radioBearerConfig\n"
                        + "  srb-Identity : 1\n";
        assertTrue(NetworkScanner.isNsgOtaStructurallyTruncated(shortOtaSetup,
                SignalingParser.parse("RRCSetup", shortOtaSetup)));

        String completeOtaSib1 = cappedSib1
                + "       [1] : 0\n"
                + " servingCellConfigCommon\n"
                + "  p0-NominalWithGrant : -74\n";
        assertFalse(NetworkScanner.isNsgLineCapped(completeOtaSib1));
        assertFalse(NetworkScanner.isNsgOtaStructurallyTruncated(completeOtaSib1,
                SignalingParser.parse("SIB1", completeOtaSib1)));

        // 4. FlightGate Decision strings for truncated signaling
        FlightGate.Decision dReady = new FlightGate.Decision(FlightGate.State.READY, 0, 0L);
        assertTrue(dReady.hideNrVendor(false));
        assertEquals("信令截断", dReady.placeholder(false, true));
        assertEquals("信令不全", dReady.placeholder(false, false));
        String readyTruncNote = dReady.detailNote(false, false, true);
        assertNotNull(readyTruncNote);
        assertTrue(readyTruncNote.contains("被截断"));
        assertFalse(dReady.hideNrVendor(true));
        assertEquals("未识别", dReady.placeholder(true, true));

        FlightGate.Decision dSwitched = new FlightGate.Decision(FlightGate.State.SWITCHED, 0, 0L);
        assertEquals("信令截断", dSwitched.placeholder(false, true));
        String switchedTruncNote = dSwitched.detailNote(false, false, true);
        assertNotNull(switchedTruncNote);
        assertTrue(switchedTruncNote.contains("被截断"));

        FlightGate.Decision dBypass = new FlightGate.Decision(FlightGate.State.BYPASS, 0, 0L);
        assertEquals("信令截断", dBypass.placeholder(false, true));
        assertNull(dBypass.placeholder(true, true));
        String bypassTruncNote = dBypass.detailNote(false, false, true);
        assertNotNull(bypassTruncNote);
        assertTrue(bypassTruncNote.contains("被截断"));
    }
}
