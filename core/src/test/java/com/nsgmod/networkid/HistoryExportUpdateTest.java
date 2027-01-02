package com.nsgmod.networkid;

import com.nsgmod.networkid.NetworkHistoryStore.HistoryEntry;
import com.nsgmod.networkid.NetworkHistoryStore.ModeFilter;
import com.nsgmod.networkid.NetworkIdEngine.CellContext;
import com.nsgmod.networkid.NetworkIdEngine.ResultSnapshot;
import com.nsgmod.networkid.SampleExporter.ExportSample;
import com.nsgmod.networkid.SignalingModels.ConfidenceLevel;
import com.nsgmod.networkid.SignalingModels.ScoreBreakdown;
import com.nsgmod.networkid.UpdateChecker.UpgradeRejectReason;

import org.junit.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

/**
 * Tests local identification history, sanitized sample export + round-trip verification,
 * detailed capability presentation, and upgrade/signature/versionCode rules.
 */
public class HistoryExportUpdateTest {

    @Test
    public void testHistoryDedupFilterPersistenceAndOneWayIsolation() {
        NetworkIdEngine engine = new NetworkIdEngine();
        CellContext c1 = new CellContext("46000", null, null, 504990, 11);
        engine.ingest(SignalingParser.parse("SIB1",
                "NR5G RRC OTA Packet\n Physical Cell Id : 11\n Frequency : 504990\n"
                        + "servingCellConfigCommon\n  p0-nominal : -76\n  p0-NominalWithGrant : -96\n"), c1, 100L);
        ResultSnapshot s1 = engine.getResult(c1);

        NetworkHistoryStore store = new NetworkHistoryStore();
        long t0 = 1_700_000_000_000L;
        assertTrue(store.record(s1, c1, "NR-SA", false, t0));
        // Duplicate unchanged observation on same cell MUST NOT spam history
        assertFalse(store.record(s1, c1, "NR-SA", false, t0 + 5_000L));
        assertEquals(1, store.size());

        // Switching to replay or different cell/conclusion records new entry
        assertTrue(store.record(s1, new CellContext("46001", null, null, 627264, 22), "NR-SA", true, t0 + 10_000L));
        assertEquals(1, store.list(ModeFilter.LIVE, t0 + 10_000L).size());
        assertEquals(1, store.list(ModeFilter.REPLAY, t0 + 10_000L).size());

        // Serialization round-trip
        String serialized = store.exportSerialized();
        NetworkHistoryStore restored = new NetworkHistoryStore();
        restored.importSerialized(serialized, t0 + 20_000L);
        assertEquals(2, restored.size());

        // TTL expiry (> 7 days past entry 2 at t0 + 10_000L)
        assertEquals(0, restored.list(ModeFilter.ALL, t0 + NetworkHistoryStore.MAX_AGE_MS + 20_000L).size());

        // Disabling persistence clears exported data
        restored.setPersistenceEnabled(false);
        assertEquals("", restored.exportSerialized());

        // History never leaks into a fresh NetworkIdEngine for another cell
        NetworkIdEngine clean = new NetworkIdEngine();
        assertNull(clean.getResult(c1).nrVendor);
    }

    @Test
    public void testSanitizedSampleExportRedactionAndRoundTripReproduction() {
        NetworkIdEngine engine = new NetworkIdEngine();
        CellContext ctx = new CellContext("46001", null, null, 627264, 209);
        engine.ingest(SignalingParser.parse("SIB1",
                "NR5G RRC OTA Packet\n Physical Cell Id : 209\n Frequency : 627264\n"
                        + " NR Global Cell Identity : 0x064f000a0e437003\n"
                        + "servingCellConfigCommon\n  p0-nominal : -100\n  ssb-PositionsInBurst\n    inOneGroup : '11110000'B\n"), ctx, 100L);
        engine.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "NR5G RRC OTA Packet\n Physical Cell Id : 209\n Frequency : 627264\n"
                        + "dl-dcch -> c1 -> rrcReconfiguration\n masterCellGroup\n  spCellConfig\n"
                        + "   spCellConfigDedicated\n    initialDownlinkBWP\n     pdcch-Config -> setup\n"
                        + "      pdcch-DMRS-ScramblingID : 1217\n"
                        + "   sCellToAddModList\n    [0]\n     sCellIndex : 1\n     sCellConfigCommon\n      physCellId : 50\n"
                        + "     sCellConfigDedicated\n      pdcch-DMRS-ScramblingID : 1058\n"), ctx, 200L);

        ResultSnapshot snap = engine.getResult(ctx);
        assertEquals("爱立信", snap.nrVendor);

        // Include synthetic PII in userLabel and verify sanitizeText strips everything sensitive
        String dirtyLabel = "IMSI=460001234567890 IMEI=861234567890123 ICCID=89860012345678901234 "
                + "13800138000 GUTI=0x12345 lat=31.2304,121.4737 C:\\Users\\alice\\trace.log "
                + "/storage/emulated/0/nsg.pcap cellIdentity=0x64f000a";
        ExportSample sample = SampleExporter.buildSample(
                snap, ctx, "NR-SA", "1.3.0", false, 5000L, dirtyLabel, 100);

        String json = sample.toJson();
        String summary = sample.formatReadableSummary();

        for (String forbidden : new String[]{"460001234567890", "861234567890123", "89860012345678901234",
                "13800138000", "0x12345", "31.2304", "alice", "/storage/emulated", "0x064f000a", "209"}) {
            assertFalse("Sensitive token leaked into JSON: " + forbidden, json.contains(forbidden));
            assertFalse("Sensitive token leaked into summary: " + forbidden, summary.contains(forbidden));
        }

        // Consistent PCI shift (+100): NR 209 -> 309, scram 1217 -> 1317 (still 309+1008!), SCell 50 -> 150, scram 1058 -> 1158!
        assertEquals(Integer.valueOf(309), sample.transformedNrPci);
        assertTrue(json.contains("1317"));
        assertTrue(json.contains("1158"));
        assertTrue(json.contains("627264")); // ARFCN retained with disclosure
        assertTrue(json.contains("可识别性"));

        // JSON reload + re-evaluation reproduces identical conclusion and scores!
        ExportSample reloaded = SampleExporter.fromJson(json);
        assertNotNull(reloaded);
        assertEquals(sample.ruleVersion, reloaded.ruleVersion);
        assertEquals(sample.transformedNrPci, reloaded.transformedNrPci);

        ScoreBreakdown reScored = SampleExporter.reEvaluate(reloaded);
        assertEquals(snap.nrVendor, reScored.resolvedVendor);
        assertEquals(ConfidenceLevel.CONFIRMED, reScored.confidence);
        assertEquals(snap.nrScoreBreakdown.candidates.get(0).totalHalfPoints,
                reScored.candidates.get(0).totalHalfPoints);
    }

    @Test
    public void testUpgradeVersionDiscoveryAndSignatureChecks() {
        // 1. 1.2.4 discovers 1.3.0 automatically by versionName
        assertTrue(UpdateChecker.isNewer("1.3.0", "1.2.4"));
        // 2. Installed 1.3.0 checking same-name 1.3.0 release returns false (known versionName-only auto-discovery limit)
        assertFalse(UpdateChecker.isNewer("1.3.0", "1.3.0"));

        Set<String> certA = new HashSet<>();
        certA.add("d85eb3f7ab8cb50efc3abad26b3475d81fe7d46cc24a6678986cc94b2b601675");
        Set<String> certB = new HashSet<>();
        certB.add("0000000000000000000000000000000000000000000000000000000000000000");

        // 3. Upgrade 1.2.4 (16) -> 1.3.0 (18) AND withdrawn 1.3.0 (17) -> 1.3.0 (18) with same cert PASSES
        assertEquals(UpgradeRejectReason.OK,
                UpdateChecker.verifyUpgradeMeta("com.nsgmod.networkid", "com.nsgmod.networkid", 16L, 18L, certA, certA));
        assertEquals(UpgradeRejectReason.OK,
                UpdateChecker.verifyUpgradeMeta("com.nsgmod.networkid", "com.nsgmod.networkid", 17L, 18L, certA, certA));

        // 4. Same versionCode or downgrade MUST fail
        assertEquals(UpgradeRejectReason.VERSION_NOT_HIGHER,
                UpdateChecker.verifyUpgradeMeta("com.nsgmod.networkid", "com.nsgmod.networkid", 18L, 18L, certA, certA));
        assertEquals(UpgradeRejectReason.VERSION_NOT_HIGHER,
                UpdateChecker.verifyUpgradeMeta("com.nsgmod.networkid", "com.nsgmod.networkid", 18L, 17L, certA, certA));

        // 5. Wrong signature / missing signature / wrong package MUST fail
        assertEquals(UpgradeRejectReason.SIGNATURE_MISMATCH,
                UpdateChecker.verifyUpgradeMeta("com.nsgmod.networkid", "com.nsgmod.networkid", 16L, 18L, certA, certB));
        assertEquals(UpgradeRejectReason.SIGNATURE_MISSING,
                UpdateChecker.verifyUpgradeMeta("com.nsgmod.networkid", "com.nsgmod.networkid", 16L, 18L, certA, new HashSet<>()));
        assertEquals(UpgradeRejectReason.PACKAGE_MISMATCH,
                UpdateChecker.verifyUpgradeMeta("com.nsgmod.networkid", "com.other.app", 16L, 18L, certA, certA));
    }

    @Test
    public void testCapabilitiesDetailAccuracyAndCacheTtl() {
        long[] clockMs = {1_000_000L};
        NetworkIdEngine engine = new NetworkIdEngine();
        engine.setRatHint("NR-SA");
        engine.setSessionMeta("实时测试", 60_000L, () -> clockMs[0]);
        CellContext ctx = new CellContext("46000", null, null, 504990, 11,
                null, null, 41, 4, SignalingModels.AttributionStatus.EXACT, true, null);

        engine.ingest(SignalingParser.parse("SIB1",
                "NR5G RRC OTA Packet\n Physical Cell Id : 11\n Frequency : 504990\n"
                        + "servingCellConfigCommon\n  p0-nominal : -100\n"
                        + "  ssb-PositionsInBurst\n    inOneGroup : '11110000'B\n"
                        + "  rach-ConfigCommon -> setup\n    restrictedSetConfig : restrictedSetTypeB\n"
                        + "  tdd-UL-DL-ConfigurationCommon\n    referenceSubcarrierSpacing : kHz30\n    pattern1\n"
                        + "      dl-UL-TransmissionPeriodicity : ms5\n      nrofDownlinkSlots : 7\n"
                        + "      nrofDownlinkSymbols : 6\n      nrofUplinkSlots : 2\n      nrofUplinkSymbols : 4\n"), ctx, 100L);
        engine.ingest(SignalingParser.parse("DL_DCCH / RRCReconfiguration",
                "NR5G RRC OTA Packet\n Physical Cell Id : 11\n Frequency : 504990\n"
                        + "dl-dcch -> c1 -> rrcReconfiguration\n masterCellGroup\n  spCellConfig\n   spCellConfigDedicated\n"
                        + "    initialDownlinkBWP\n     pdsch-Config -> setup\n      mcs-Table-r17 : qam1024\n"), ctx, 200L);

        ResultSnapshot snap = engine.getResult(ctx);
        // 1.3.0 compact default details (1.2.4 style + SSB/RedCap/SUL concise lines)
        String details = String.join("\n", snap.formatDetailLines("NR-SA"));
        assertTrue(details, details.contains("SSB波束：4（广播） / 4（实测）"));
        assertTrue(details, details.contains("上下行配比：8:2"));
        assertTrue(details, details.contains("下行1024QAM：支持"));
        assertTrue(details, details.contains("高铁专网：疑似"));
        assertFalse("Missing RedCap must stay hidden in compact details, never '不支持'",
                details.contains("RedCap：不支持"));

        // All full diagnostic explanations live in the long-press Advanced Details dialog
        String advDetails = String.join("\n", snap.formatAdvancedLines("NR-SA", false, null));
        assertTrue(advDetails.contains("广播配置 4 个位置"));
        assertTrue(advDetails.contains("实测波束 4 个"));
        assertTrue(advDetails.contains("灵活符号不作为已调度上下行方向"));
        assertTrue(advDetails.contains("实际调度启用需以物理层MCS统计为准"));
        assertTrue(advDetails.contains("仅受限集配置，不足以单独确认高铁专网"));
        assertTrue(advDetails.contains("状态未知")); // Missing RedCap must not claim unsupported

        // Cache TTL expiration check
        clockMs[0] += 61_000L;
        ResultSnapshot expired = engine.getResult(ctx);
        assertNull("Expired cache entry must not be reused", expired.tddSlot);
    }
}
