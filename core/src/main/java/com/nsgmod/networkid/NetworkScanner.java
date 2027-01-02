package com.nsgmod.networkid;

import com.nsgmod.networkid.NetworkIdEngine.CellContext;
import com.nsgmod.networkid.NetworkIdEngine.ResultSnapshot;
import com.nsgmod.networkid.SignalingModels.CompletenessState;
import com.nsgmod.networkid.SignalingModels.Direction;
import com.nsgmod.networkid.SignalingParser.ParsedSignaling;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * State for one source and module. Unifies background scanning, pause/resume interval
 * persistence, retry tracking, manual detail ingestion, and truncation checking.
 */
final class NetworkScanner {
    static final int NSG_PREVIEW_LINE_CAP = 20;
    private static final int BATCH_STEP_LIMIT = 400;
    private static final int INCREMENTAL_HEAD_LIMIT = 120;
    private static final int MAX_RETRY_KEYS = 64;
    private static final int MAX_TOTAL_DEEP_STEPS = 2000;

    private final HostBindings host;
    private final NetworkIdEngine engine = new NetworkIdEngine();
    private final Map<Long, Integer> attempts = new LinkedHashMap<Long, Integer>(512, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, Integer> eldest) {
            return size() > 2048;
        }
    };
    private final LinkedHashSet<Long> retryKeys = new LinkedHashSet<>();

    private CellContext cell;
    private String rat = "";
    private long lastScan = -1;
    private long changedAt;
    private boolean pendingDeep;
    private long minScanKey;
    private long lastCursor = -1L;
    private long maxInspectedKey = -1L;
    private long pendingResumeFromKey = -1L;
    private long pendingStopAtKey = -1L;
    private int deepStepsAccumulated;

    NetworkScanner(HostBindings host) {
        this.host = host;
    }

    NetworkIdEngine engine() {
        return engine;
    }

    ResultSnapshot result() {
        return engine.getResult(cell);
    }

    String rat() {
        return rat;
    }

    CellContext cell() {
        return cell;
    }

    void setSessionMeta(String sourceLabel, long ttlMs, NetworkIdEngine.Clock clock) {
        engine.setSessionMeta(sourceLabel, ttlMs, clock);
    }

    void setMinScanKey(long minKey) {
        this.minScanKey = Math.max(0L, minKey);
    }

    void resetForFlight(long minKey) {
        engine.clear();
        resetScanState();
        this.minScanKey = Math.max(0L, minKey);
    }

    private void resetScanState() {
        attempts.clear();
        retryKeys.clear();
        pendingDeep = true;
        lastScan = -1;
        maxInspectedKey = -1L;
        pendingResumeFromKey = -1L;
        pendingStopAtKey = -1L;
        deepStepsAccumulated = 0;
    }

    boolean incomplete() {
        if (pendingResumeFromKey >= 0 || !retryKeys.isEmpty()) return true;
        ResultSnapshot snap = result();
        if (snap.completenessState == CompletenessState.TRUNCATED) return true;
        if (snap.shared == null) return true;
        if (NetworkIdEngine.isLteMode(rat)) return snap.lteVendor == null;
        if (!snap.hasSufficientNrSignaling(rat)) return true;
        return snap.nrVendor == null || snap.nrVendor.startsWith("疑似")
                || (snap.tddSlot == null && !snap.explicitFdd);
    }

    boolean update(CellReader reader, String hint, long now) {
        if (lastCursor >= 0 && reader.cursor >= 0 && reader.cursor < lastCursor) {
            // 1.3.0: replay rewind must clear future-key engine state, not just scan progress.
            engine.clear();
            resetScanState();
        }
        lastCursor = reader.cursor;

        String mode = reader.rat(hint);
        CellContext next = reader.header(mode);
        boolean changed = !mode.equals(rat) || !sameCell(cell, next);
        if (changed) {
            if (mode.equals(rat) && cell != null) {
                if (Objects.equals(next.lteEarfcn, cell.lteEarfcn)
                        && Objects.equals(next.ltePci, cell.ltePci)
                        && cell.lteEci != null && next.lteEci != null && !cell.lteEci.equals(next.lteEci)) {
                    // 1.3.0: keep the old station's evidence; open a new station period instead of wiping.
                    engine.markLteSiteSwitch(next.lteEarfcn, next.ltePci, next.lteEci, reader.cursor);
                }
                if (Objects.equals(next.nrArfcn, cell.nrArfcn) && Objects.equals(next.nrPci, cell.nrPci)
                        && cell.headerCellId != null && next.headerCellId != null
                        && !cell.headerCellId.equals(next.headerCellId)) {
                    engine.markNrSiteSwitch(next.nrArfcn, next.nrPci, next.headerCellId, reader.cursor);
                }
            }
            changedAt = now;
            rat = mode;
            engine.setRatHint(rat);
            cell = next;
        }
        return changed;
    }

    boolean isSettling(long now) {
        return now - changedAt < FlightGate.COLLECT_WINDOW_MS;
    }

    boolean due(long now) {
        if (pendingResumeFromKey >= 0 || pendingDeep) return true;
        boolean settling = isSettling(now) && incomplete();
        return lastScan < 0 || now - lastScan >= (settling ? 350 : 1200);
    }

    private static boolean sameCell(CellContext a, CellContext b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return Objects.equals(NetworkIdEngine.normalizePlmn(a.plmn), NetworkIdEngine.normalizePlmn(b.plmn))
                && Objects.equals(a.lteEarfcn, b.lteEarfcn)
                && Objects.equals(a.ltePci, b.ltePci)
                && Objects.equals(a.nrArfcn, b.nrArfcn)
                && Objects.equals(a.nrPci, b.nrPci)
                && Objects.equals(a.lteEci, b.lteEci)
                && Objects.equals(a.headerCellId, b.headerCellId);
    }

    private static final class DecodedPacket {
        final long msgKey;
        final String title;
        final String detail;
        final int requestedMaxLines;

        DecodedPacket(long msgKey, String title, String detail, int requestedMaxLines) {
            this.msgKey = msgKey;
            this.title = title;
            this.detail = detail;
            this.requestedMaxLines = requestedMaxLines;
        }
    }

    interface Active {
        boolean check();
    }

    void scan(CellReader reader, long now, boolean deep, Active active)
            throws ReflectiveOperationException {
        scan(reader, now, deep, active, () -> false);
    }

    boolean scan(CellReader reader, long now, boolean deep, Active active, Active paused)
            throws ReflectiveOperationException {
        lastScan = now;
        Object headIt = reader.messages(reader.cursor);
        if (headIt == null) {
            pendingDeep = false;
            pendingResumeFromKey = -1L;
            return true;
        }

        boolean wantDeep = deep || pendingDeep || attempts.isEmpty() || isSettling(now);
        int stepBudget = wantDeep ? BATCH_STEP_LIMIT : INCREMENTAL_HEAD_LIMIT;
        int stepsUsed = 0;
        boolean interrupted = false;
        List<DecodedPacket> batch = new ArrayList<>();

        long batchTopKey = -1L;
        long previousMax = maxInspectedKey;

        // Phase 1: Always inspect newly arrived head messages above previousMax first
        boolean headReachedPrevious = false;
        long headGapResume = -1L;
        for (; stepsUsed < stepBudget && !(boolean) host.end.invoke(headIt); ) {
            if (!active.check()) return true;
            if (paused.check()) {
                interrupted = true;
                long pausedKey = (long) host.key.invoke(headIt);
                if (previousMax < 0 || pausedKey > previousMax) {
                    headGapResume = pausedKey;
                }
                break;
            }
            long key = (long) host.key.invoke(headIt);
            if (minScanKey > 0 && key <= minScanKey) {
                pendingResumeFromKey = -1L;
                pendingStopAtKey = -1L;
                headReachedPrevious = true;
                break;
            }
            if (previousMax >= 0 && key <= previousMax) {
                // Already inspected down from previousMax in an earlier pass; jump to resume tail
                headReachedPrevious = true;
                break;
            }
            if (batchTopKey < 0) batchTopKey = key;
            stepsUsed++;
            if (key >= 0 && key <= reader.cursor) {
                inspectOneMessage(reader, headIt, key, batch);
            }
            host.prev.invoke(headIt);
            if (!(boolean) host.end.invoke(headIt)) {
                long nextKey = (long) host.key.invoke(headIt);
                if (previousMax >= 0 && nextKey <= previousMax) {
                    headReachedPrevious = true;
                    break;
                }
                headGapResume = nextKey;
            } else {
                headGapResume = -1L;
                headReachedPrevious = true;
            }
        }
        if (batchTopKey >= 0 && batchTopKey > maxInspectedKey) {
            maxInspectedKey = batchTopKey;
        }
        if (previousMax < 0) {
            if (!interrupted && (boolean) host.end.invoke(headIt)) {
                pendingResumeFromKey = -1L;
                pendingStopAtKey = -1L;
            } else if (headGapResume >= 0) {
                pendingResumeFromKey = headGapResume;
                pendingStopAtKey = -1L;
            }
        } else if (!headReachedPrevious && headGapResume > previousMax) {
            // 1.3.0: fast-forward or pause over >stepBudget new messages must resume the gap!
            pendingResumeFromKey = headGapResume;
            pendingStopAtKey = previousMax;
            deepStepsAccumulated = 0;
        }

        // Phase 2: Continue interrupted or >400-step deep historical range without re-walking skipped blocks
        boolean moreDeepWork = false;
        if (!interrupted && pendingResumeFromKey >= 0
                && (minScanKey <= 0 || pendingResumeFromKey > minScanKey)
                && deepStepsAccumulated < MAX_TOTAL_DEEP_STEPS) {
            if (stepsUsed < stepBudget) {
                Object tailIt = reader.messages(pendingResumeFromKey);
                int tailSeen = 0;
                while (tailIt != null && stepsUsed < stepBudget && !(boolean) host.end.invoke(tailIt)
                        && deepStepsAccumulated < MAX_TOTAL_DEEP_STEPS) {
                    if (!active.check()) return true;
                    if (paused.check()) {
                        interrupted = true;
                        pendingResumeFromKey = (long) host.key.invoke(tailIt);
                        break;
                    }
                    long key = (long) host.key.invoke(tailIt);
                    if ((minScanKey > 0 && key <= minScanKey)
                            || (pendingStopAtKey >= 0 && key <= pendingStopAtKey)) {
                        pendingResumeFromKey = -1L;
                        pendingStopAtKey = -1L;
                        break;
                    }
                    stepsUsed++;
                    deepStepsAccumulated++;
                    Integer tries = attempts.get(key);
                    if (tries != null && tries >= 2) {
                        if (++tailSeen >= 30) {
                            pendingResumeFromKey = -1L;
                            break;
                        }
                    } else if (key >= 0 && key <= reader.cursor) {
                        tailSeen = 0;
                        inspectOneMessage(reader, tailIt, key, batch);
                    }
                    host.prev.invoke(tailIt);
                    if ((boolean) host.end.invoke(tailIt)) {
                        pendingResumeFromKey = -1L;
                        break;
                    }
                    pendingResumeFromKey = (long) host.key.invoke(tailIt);
                }
                if (!interrupted && pendingResumeFromKey >= 0
                        && (minScanKey <= 0 || pendingResumeFromKey > minScanKey)
                        && deepStepsAccumulated < MAX_TOTAL_DEEP_STEPS) {
                    moreDeepWork = true;
                } else if (!interrupted && deepStepsAccumulated >= MAX_TOTAL_DEEP_STEPS) {
                    pendingResumeFromKey = -1L;
                }
            } else {
                moreDeepWork = true;
            }
        }

        // Phase 3: Retry bounded failed-decode keys when idle and not interrupted
        if (!interrupted && !retryKeys.isEmpty() && stepsUsed < stepBudget) {
            Iterator<Long> it = retryKeys.iterator();
            while (it.hasNext() && stepsUsed < stepBudget && active.check()) {
                if (paused.check()) {
                    interrupted = true;
                    break;
                }
                long rKey = it.next();
                if (minScanKey > 0 && rKey <= minScanKey || rKey > reader.cursor) {
                    it.remove();
                    continue;
                }
                Integer tries = attempts.get(rKey);
                if (tries != null && tries >= 2) {
                    it.remove();
                    continue;
                }
                Object msgIt = reader.messages(rKey);
                it.remove();
                stepsUsed++;
                if (msgIt != null && (long) host.key.invoke(msgIt) == rKey) {
                    inspectOneMessage(reader, msgIt, rKey, batch);
                }
            }
        }

        // Process older packets first so newer handover / SIB1 / release takes precedence
        for (int i = batch.size() - 1; i >= 0 && active.check(); i--) {
            DecodedPacket packet = batch.get(i);
            ingest(reader, packet.msgKey, packet.title, packet.detail, packet.requestedMaxLines);
        }

        if (interrupted || moreDeepWork) {
            lastScan = -1;
            pendingDeep = true;
            return !interrupted;
        }
        pendingDeep = false;
        return true;
    }

    private void inspectOneMessage(CellReader reader, Object it, long key, List<DecodedPacket> batch)
            throws ReflectiveOperationException {
        Integer tries = attempts.get(key);
        if (tries != null && tries >= 2) return;

        Object raw = host.value.invoke(it);
        String title = raw == null ? "" : raw.toString().trim();
        if (!isRelevantMessageTitle(title)) {
            attempts.put(key, 2);
            retryKeys.remove(key);
            return;
        }
        String detail = host.printDetail(reader.data, key, 0);
        if (isValidDecodedDetail(detail)) {
            batch.add(new DecodedPacket(key, title, detail, 0));
            attempts.put(key, 2);
            retryKeys.remove(key);
        } else {
            int nextTry = tries == null ? 1 : 2;
            attempts.put(key, nextTry);
            if (nextTry < 2) enqueueRetry(key);
            else retryKeys.remove(key);
        }
    }

    private void enqueueRetry(long key) {
        if (retryKeys.size() >= MAX_RETRY_KEYS) {
            Iterator<Long> first = retryKeys.iterator();
            if (first.hasNext()) {
                first.next();
                first.remove();
            }
        }
        retryKeys.add(key);
    }

    boolean acceptDetail(CellReader reader, long key, String body) throws ReflectiveOperationException {
        return acceptDetail(reader, key, body, 0);
    }

    boolean acceptDetail(CellReader reader, long key, String body, int requestedMaxLines)
            throws ReflectiveOperationException {
        if (key < 0 || key > reader.cursor || (minScanKey > 0 && key <= minScanKey)
                || !isValidDecodedDetail(body)) return false;
        Object it = reader.messages(key);
        if (it == null || (long) host.key.invoke(it) != key) return false;
        Object raw = host.value.invoke(it);
        String title = raw == null ? "" : raw.toString().trim();
        if (!isRelevantMessageTitle(title)) {
            return false;
        }
        if (!ingest(reader, key, title, body, requestedMaxLines)) return false;
        if (requestedMaxLines <= 0) {
            attempts.put(key, 2);
            retryKeys.remove(key);
        }
        return true;
    }

    static boolean isNsgLineCapped(String detail) {
        if (detail == null || !detail.endsWith("\n")) return false;
        return countNewlines(detail) == NSG_PREVIEW_LINE_CAP;
    }

    private static int countNewlines(String s) {
        int lines = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '\n') lines++;
        }
        return lines;
    }

    static boolean isNsgOtaStructurallyTruncated(String body, ParsedSignaling parsed) {
        if (body == null || parsed == null) return false;
        boolean hasFullOtaHeader = body.contains("Pdu Number")
                && (body.contains("Physical Cell Id")
                || body.contains("NR5G RRC OTA Packet")
                || body.contains("LTE RRC OTA Packet"));
        if (parsed.isNrSib1 && !parsed.isNrRrcReconfig) {
            if ((hasFullOtaHeader || (body.contains("bcch-dl-sch") && body.contains("cellAccessRelatedInfo")))
                    && !body.contains("servingCellConfigCommon")) {
                return true;
            }
        }
        if (parsed.isNrRrcSetup) {
            if ((hasFullOtaHeader || (body.contains("dl-ccch") && body.contains("rrcSetup")))
                    && !body.contains("masterCellGroup")) {
                return true;
            }
        }
        if (parsed.isNrUeCapEnquiry) {
            if ((hasFullOtaHeader || (body.contains("dl-dcch") && body.contains("ueCapabilityEnquiry")))
                    && !body.contains("ue-CapabilityRAT-RequestList")
                    && !body.contains("frequencyBandListFilter")
                    && !body.contains("bandNR")) {
                return true;
            }
        }
        return false;
    }

    static boolean isTruncatedDetail(String body, ParsedSignaling parsed, int requestedMaxLines) {
        if (parsed == null) return true;
        if (parsed.isTruncated || isNsgOtaStructurallyTruncated(body, parsed)) {
            return true;
        }
        if (requestedMaxLines > 0 && countNewlines(body) == requestedMaxLines) {
            return true;
        }
        // On full decode (requestedMaxLines <= 0), do NOT blindly reject a complete 20-line packet;
        // only reject 20-line capped dumps that lack structural completion (e.g. trial-mode preview truncation).
        if (isNsgLineCapped(body)) {
            if (parsed.isNrRrcSetup && !body.contains("spCellConfig") && !body.contains("pucch-PowerControl")
                    && !body.contains("pucch-Config") && !body.contains("rlf-TimersAndConstants")) {
                return true;
            }
            if (!parsed.hasAnySignal()) {
                return true;
            }
        }
        return false;
    }

    private boolean ingest(CellReader reader, long key, String title, String body, int requestedMaxLines) {
        ParsedSignaling parsed = SignalingParser.parse(title, body);
        if (parsed.direction == Direction.UPLINK) {
            return false;
        }
        if (isTruncatedDetail(body, parsed, requestedMaxLines)) {
            parsed = SignalingParser.truncatedOf(parsed);
        }
        if (parsed.isTruncated) {
            engine.ingest(parsed, reader.forPacket(key, parsed, cell), key);
            return true;
        }
        if (!parsed.hasAnySignal()) return false;
        engine.ingest(parsed, reader.forPacket(key, parsed, cell), key);
        return true;
    }

    private static boolean isValidDecodedDetail(String s) {
        return s != null && s.length() >= 40
                && (s.indexOf('\n') >= 0 || s.indexOf(':') >= 0 || s.indexOf('{') >= 0);
    }

    static boolean isRelevantMessageTitle(String title) {
        if (title == null || title.isEmpty()) return true;
        String lower = title.toLowerCase(Locale.ROOT);
        if (lower.contains("measurement")
                || lower.contains("paging")
                || lower.contains("ul_dcch")
                || lower.contains("ul-dcch")
                || lower.contains("ul_ccch")
                || lower.contains("ul-ccch")
                || lower.contains("complete")
                || lower.contains("request")
                || lower.contains("capabilityinfo")
                || lower.contains("capability info")
                || lower.contains("informationtransfer")
                || lower.contains("information transfer")
                || lower.contains("securitymode")
                || lower.contains("security mode")
                || lower.contains("countercheck")
                || lower.contains("rrcrelease")
                || lower.contains("rrcconnectionrelease")
                || lower.contains("reject")) {
            return false;
        }
        if (lower.equals("mib") || lower.endsWith(" mib") || lower.contains(": mib")) {
            return false;
        }
        return lower.contains("sib")
                || lower.contains("systeminfo")
                || lower.contains("system info")
                || lower.contains("bcch")
                || lower.contains("capab")
                || lower.contains("enquiry")
                || lower.contains("setup")
                || lower.contains("resume")
                || lower.contains("reconfig")
                || lower.contains("mobility")
                || lower.contains("dl_ccch")
                || lower.contains("dl-ccch")
                || lower.contains("dl_dcch")
                || lower.contains("dl-dcch");
    }
}
