package com.nsgmod.networkid;

import com.nsgmod.networkid.HostBindingsTest.*;
import com.nsgmod.networkid.NetworkIdEngine.CellContext;
import com.nsgmod.networkid.NetworkIdEngine.ResultSnapshot;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * Stress and performance checks on long logs (600+ messages), 50+ cell switches,
 * concurrent host/scanner printDetail calls, and bounded memory/cache behavior.
 */
public class StressPerformanceTest {
    private static final String TITLE = "Common::Message::Message_Title";

    @Test
    public void testLongLogFrequentCellSwitchesAndConcurrency() throws Exception {
        long startNs = System.nanoTime();
        HostBindings host = new HostBindings(Header.class, DataSource.class, Property.class, Property.Iterator.class);
        DataSource ds = new DataSource();
        ds.add(0, "Common::Radio::Radio_Technology_Mode", 1, 4096);

        // Simulate 55 cell switches across 660 messages (mixing SIB1, Paging storms, RRCReconfiguration, SCells)
        for (int st = 0; st < 55; st++) {
            long baseKey = st * 12L + 10L;
            int pci = (st % 200) + 1;
            int arfcn = (st % 2 == 0) ? 504990 : 627264;
            ds.add(0, "NR5G::Serving_Cell::NR_ARFCN_SSB", baseKey, arfcn);
            ds.add(0, "NR5G::Serving_Cell::NR_PCI", baseKey, pci);
            ds.add(0, "NR5G::Serving_Cell::NR_CellID", baseKey, st + 1);

            ds.add(0, TITLE, baseKey + 1, "SIB1");
            ds.details.put(baseKey + 1, "NR5G RRC OTA Packet\n Physical Cell Id : " + pci + "\n Frequency : " + arfcn + "\n"
                    + "bcch-dl-sch -> c1 -> systemInformationBlockType1\n"
                    + " cellAccessRelatedInfo\n  cellIdentity : '" + String.format("%36s", Integer.toBinaryString(st + 1)).replace(' ', '0') + "'B\n"
                    + " servingCellConfigCommon\n  p0-nominal : -100\n");

            for (int p = 2; p <= 8; p++) {
                ds.add(0, TITLE, baseKey + p, "Paging");
                ds.details.put(baseKey + p, "paging");
            }

            ds.add(0, TITLE, baseKey + 10, "DL_DCCH / RRCReconfiguration");
            ds.details.put(baseKey + 10, "NR5G RRC OTA Packet\n Physical Cell Id : " + pci + "\n Frequency : " + arfcn + "\n"
                    + "dl-dcch -> c1 -> rrcReconfiguration\n masterCellGroup\n  spCellConfig\n   spCellConfigDedicated\n"
                    + "    initialDownlinkBWP\n     pdcch-Config -> setup\n      pdcch-DMRS-ScramblingID : " + (pci + 1008) + "\n"
                    + "  sCellToAddModList\n   [0]\n    sCellIndex : 1\n    sCellConfigCommon\n     physCellId : " + (pci + 1) + "\n"
                    + "    sCellConfigDedicated\n     lte-CRS-ToMatchAround -> setup\n");
        }

        long cursor = 55 * 12L + 20L;
        CellReader reader = new CellReader(host, ds, 0, cursor);
        NetworkScanner scanner = new NetworkScanner(host);
        scanner.update(reader, "NR-SA", 1000L);

        // Concurrent host manual printDetail stress while scanner runs multi-batch deep scan
        AtomicInteger hostActive = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(1);
        Thread hostThread = new Thread(() -> {
            try {
                for (int i = 0; i < 40; i++) {
                    hostActive.incrementAndGet();
                    try {
                        long k = (i * 12L) + 20L;
                        String body = host.printDetail(ds, k, 0);
                        assertNotNull(body);
                    } finally {
                        hostActive.decrementAndGet();
                    }
                    Thread.sleep(2);
                }
            } catch (Exception ignored) {
            } finally {
                done.countDown();
            }
        });
        hostThread.start();

        int batches = 0;
        while ((scanner.incomplete() || scanner.due(2000L + batches * 400L)) && batches < 20) {
            boolean completed = scanner.scan(reader, 2000L + batches * 400L, true,
                    () -> true, () -> hostActive.get() > 0);
            batches++;
            if ("爱立信".equals(scanner.result().nrVendor)) break;
            if (!completed) Thread.sleep(3);
        }
        assertTrue(done.await(5, TimeUnit.SECONDS));
        for (int i = 0; i < 10 && (scanner.incomplete() || scanner.due(10_000L + i * 400L)); i++) {
            scanner.scan(reader, 10_000L + i * 400L, true, () -> true, () -> false);
            if ("爱立信".equals(scanner.result().nrVendor)) break;
        }

        assertFalse("Concurrent native printDetail call detected!", ds.concurrentPrint);
        ResultSnapshot snap = scanner.result();
        assertEquals("爱立信", snap.nrVendor);
        assertTrue(snap.hasSufficientNrSignaling("NR-SA"));
        // Verify repeated result rendering does not crash or leak
        for (int i = 0; i < 50; i++) {
            assertNotNull(snap.formatCompactSummary("NR-SA"));
            assertFalse(snap.formatDetailLines("NR-SA").isEmpty());
            assertFalse(snap.formatDetailedScoreLines().isEmpty());
        }

        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        assertTrue("Stress test took unexpectedly long: " + elapsedMs + "ms", elapsedMs < 15_000L);
    }

    @Test
    public void testDeterministicRepeatEvaluation() {
        NetworkIdEngine e1 = new NetworkIdEngine();
        NetworkIdEngine e2 = new NetworkIdEngine();
        CellContext ctx = new CellContext("46001", null, null, 627264, 88);
        String msg = "NR5G RRC OTA Packet\n Physical Cell Id : 88\n Frequency : 627264\n"
                + "dl-dcch -> c1 -> rrcReconfiguration\n masterCellGroup\n  spCellConfig\n   spCellConfigDedicated\n"
                + "    pucch-PowerControl\n     deltaF-PUCCH-f0 : 0\n     deltaF-PUCCH-f1 : -3\n"
                + "     deltaF-PUCCH-f2 : 6\n     deltaF-PUCCH-f3 : 0\n     deltaF-PUCCH-f4 : 0\n";
        e1.ingest(SignalingParser.parse("RRCReconfiguration", msg), ctx, 100L);
        e2.ingest(SignalingParser.parse("RRCReconfiguration", msg), ctx, 100L);

        ResultSnapshot r1 = e1.getResult(ctx);
        ResultSnapshot r2 = e2.getResult(ctx);
        assertEquals(r1.nrVendor, r2.nrVendor);
        assertEquals(r1.nrEvidence, r2.nrEvidence);
        assertEquals(r1.formatDetailLines("NR-SA"), r2.formatDetailLines("NR-SA"));
        assertEquals(r1.formatDetailedScoreLines(), r2.formatDetailedScoreLines());
    }
}
