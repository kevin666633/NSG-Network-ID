package com.nsgmod.networkid;

import com.nsgmod.networkid.NetworkIdEngine.CellContext;
import com.nsgmod.networkid.NetworkIdEngine.ResultSnapshot;
import com.nsgmod.networkid.SignalingParser.ParsedSignaling;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** State for one source and module. All calls run on a single worker. */
final class NetworkScanner {
    private final HostBindings host;
    private final NetworkIdEngine engine = new NetworkIdEngine();
    private final Map<Long, Integer> attempts = new LinkedHashMap<Long, Integer>(512, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, Integer> eldest) {
            return size() > 2048;
        }
    };

    private CellContext cell;
    private String rat = "";
    private long lastScan = -1;
    private long changedAt;
    private boolean pendingDeep;
    private long minScanKey;

    NetworkScanner(HostBindings host) {
        this.host = host;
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

    void setMinScanKey(long minKey) {
        this.minScanKey = Math.max(0L, minKey);
    }

    void resetForFlight(long minKey) {
        engine.clear();
        attempts.clear();
        pendingDeep = true;
        lastScan = -1;
        this.minScanKey = Math.max(0L, minKey);
    }

    boolean incomplete() {
        ResultSnapshot snap = result();
        if (snap.shared == null) return true;
        if (NetworkIdEngine.isLteMode(rat)) return snap.lteVendor == null;
        if (!snap.hasSufficientNrSignaling(rat)) return true;
        return snap.nrVendor == null || snap.nrVendor.startsWith("疑似")
                || (snap.tddSlot == null && !snap.explicitFdd);
    }

    boolean update(CellReader reader, String hint, long now) {
        String mode = reader.rat(hint);
        CellContext next = reader.header(mode);
        boolean changed = !mode.equals(rat) || !sameCell(cell, next);
        if (changed) {
            if (mode.equals(rat) && cell != null) {
                if (Objects.equals(next.lteEarfcn, cell.lteEarfcn)
                        && Objects.equals(next.ltePci, cell.ltePci)
                        && cell.lteEci != null && next.lteEci != null && !cell.lteEci.equals(next.lteEci)) {
                    engine.invalidateLteCell(cell.lteEarfcn, cell.ltePci);
                }
                if (Objects.equals(next.nrArfcn, cell.nrArfcn) && Objects.equals(next.nrPci, cell.nrPci)
                        && cell.headerCellId != null && next.headerCellId != null
                        && !cell.headerCellId.equals(next.headerCellId)) {
                    engine.invalidateNrCell(cell.nrArfcn, cell.nrPci);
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

        DecodedPacket(long msgKey, String title, String detail) {
            this.msgKey = msgKey;
            this.title = title;
            this.detail = detail;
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
        // Use the same cursor for live data and replay. A seek must never read future messages.
        Object it = reader.messages(reader.cursor);
        if (it == null) {
            pendingDeep = false;
            return true;
        }
        boolean wantDeep = deep || pendingDeep || attempts.isEmpty() || isSettling(now);
        int limit = wantDeep ? 400 : 120;
        int seen = 0;
        boolean interrupted = false;
        List<DecodedPacket> batch = new ArrayList<>();
        for (int step = 0; step < limit && !(boolean) host.end.invoke(it); step++) {
            if (!active.check()) return true;
            if (paused.check()) {
                interrupted = true;
                break;
            }
            long key = (long) host.key.invoke(it);
            if (minScanKey > 0 && key <= minScanKey) {
                break;
            }
            Integer tries = attempts.get(key);
            if (tries != null && tries >= 2) {
                if (++seen >= 15) break;
            } else if (key >= 0 && key <= reader.cursor) {
                seen = 0;
                Object raw = host.value.invoke(it);
                String title = raw == null ? "" : raw.toString().trim();
                if (!isRelevantMessageTitle(title)) {
                    attempts.put(key, 2);
                } else {
                    String detail = host.printDetail(reader.data, key, 0);
                    if (isValidDecodedDetail(detail)) {
                        batch.add(new DecodedPacket(key, title, detail));
                        attempts.put(key, 2);
                    } else {
                        attempts.put(key, tries == null ? 1 : 2);
                    }
                }
            }
            host.prev.invoke(it);
        }

        // Process older packets first so a later handover or SIB1 takes precedence.
        for (int i = batch.size() - 1; i >= 0 && active.check(); i--) {
            DecodedPacket packet = batch.get(i);
            ingest(reader, packet.msgKey, packet.title, packet.detail);
        }
        if (interrupted) {
            lastScan = -1;
            pendingDeep = wantDeep;
        } else {
            pendingDeep = false;
        }
        return !interrupted;
    }

    boolean acceptDetail(CellReader reader, long key, String body) throws ReflectiveOperationException {
        if (key < 0 || key > reader.cursor || (minScanKey > 0 && key <= minScanKey)
                || !isValidDecodedDetail(body)) return false;
        Object it = reader.messages(key);
        // Only accept a message on the displayed SIM. reverse(key) can return an older one.
        if (it == null || (long) host.key.invoke(it) != key) return false;
        Object raw = host.value.invoke(it);
        if (!ingest(reader, key, raw == null ? "" : raw.toString(), body)) return false;
        attempts.put(key, 2);
        return true;
    }

    static final int NSG_PREVIEW_LINE_CAP = 20;

    static boolean isNsgLineCapped(String detail) {
        if (detail == null || !detail.endsWith("\n")) return false;
        int lines = 0;
        for (int i = 0; i < detail.length(); i++) {
            if (detail.charAt(i) == '\n' && ++lines > NSG_PREVIEW_LINE_CAP) {
                return false;
            }
        }
        return lines == NSG_PREVIEW_LINE_CAP;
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

    private boolean ingest(CellReader reader, long key, String title, String body) {
        ParsedSignaling parsed = SignalingParser.parse(title, body);
        if (!parsed.isTruncated && (isNsgLineCapped(body) || isNsgOtaStructurallyTruncated(body, parsed))) {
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

    private static boolean isRelevantMessageTitle(String title) {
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
