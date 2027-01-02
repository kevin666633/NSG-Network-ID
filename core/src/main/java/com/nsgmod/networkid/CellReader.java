package com.nsgmod.networkid;

import com.nsgmod.networkid.NetworkIdEngine.CellContext;
import com.nsgmod.networkid.SignalingModels.AttributionStatus;
import com.nsgmod.networkid.SignalingParser.ParsedSignaling;

import java.lang.reflect.Array;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/** One read-only sample of the selected NSG module. Never queries a different SIM. */
final class CellReader {
    private static final String KEY_MSG_TITLE      = "Common::Message::Message_Title";
    private static final String KEY_LTE_EARFCN     = "LTE::Serving_Cell::LTE_EARFCN_PCell_DL";
    private static final String KEY_LTE_PCI        = "LTE::Serving_Cell::LTE_PCI_PCell";
    private static final String KEY_LTE_ECI        = "LTE::Serving_Cell::LTE_Uu_RRC_ECI";
    private static final String KEY_LTE_MCC        = "LTE::Serving_Cell::GUTI_MCC";
    private static final String KEY_LTE_MNC        = "LTE::Serving_Cell::GUTI_MNC";
    private static final String KEY_NR_ARFCN       = "NR5G::Serving_Cell::NR_ARFCN_SSB";
    private static final String KEY_NR_CELLS_ARFCN = "NR5G::Cell_Measurements::NR_Cells_ARFCN";
    private static final String KEY_NR_PCI         = "NR5G::Serving_Cell::NR_PCI";
    private static final String KEY_NR_MCC         = "NR5G::Serving_Cell::NR_MCC";
    private static final String KEY_NR_MNC         = "NR5G::Serving_Cell::NR_MNC";
    private static final String KEY_NR_BAND        = "NR5G::Serving_Cell::NR_Band";
    private static final String KEY_NR_BEAM_INDEX  = "NR5G::Cell_Measurements::NR_Cells_BeamIndex";

    private static final String KEY_NR_ID = "NR5G::Serving_Cell::NR_CellID";
    private static final String KEY_RAT = "Common::Radio::Radio_Technology_Mode";
    private static final String KEY_TIMESTAMP = "Common::Timestamp";

    private static final long NEIGHBOR_WINDOW_KEYS = 200L;

    private final HostBindings host;
    final Object data;
    final int module;
    final long cursor;

    CellReader(HostBindings host, Object data, int module, long cursor) {
        this.host = host;
        this.data = data;
        this.module = module;
        this.cursor = cursor;
    }

    String rat(String hint) {
        if (hint != null && !hint.isEmpty()) return hint;
        Integer mode = integer(cursor, KEY_RAT);
        if (mode == null) return "";
        if (mode == 4096) return "NR-SA";
        if (mode >= 4352) return "NR-NSA";
        if (mode >= 256 && mode < 512) return "LTE";
        return "";
    }

    CellContext header(String rat) {
        boolean sa = NetworkIdEngine.isNrSaMode(rat);
        boolean lte = NetworkIdEngine.isLteMode(rat);
        String plmn = sa ? plmn(cursor, KEY_NR_MCC, KEY_NR_MNC)
                : plmn(cursor, KEY_LTE_MCC, KEY_LTE_MNC);
        if (plmn == null && !lte && !sa) plmn = plmn(cursor, KEY_NR_MCC, KEY_NR_MNC);
        Number nrId = sa ? number(cursor, KEY_NR_ID) : null;
        String cellId = nrId != null && nrId.longValue() > 0 ? nrId.toString() : null;
        return context(cursor, plmn, cellId, !sa, !lte);
    }

    private CellContext context(long time, String plmn, String cellId, boolean lte, boolean nr) {
        Integer rawEarfcn = lte ? integer(time, KEY_LTE_EARFCN) : null;
        Integer earfcn = BandUtils.isValidLteEarfcn(rawEarfcn) ? rawEarfcn : null;
        Integer rawLtePci = lte ? integer(time, KEY_LTE_PCI) : null;
        Integer pci = BandUtils.isValidLtePci(rawLtePci) ? rawLtePci : null;
        Number eci = lte ? number(time, KEY_LTE_ECI) : null;
        Long lteId = eci != null && eci.longValue() > 0 ? eci.longValue() : null;

        Integer rawNrArfcn = nr ? integer(time, KEY_NR_ARFCN) : null;
        if (nr && !BandUtils.isValidNrArfcn(rawNrArfcn)) {
            rawNrArfcn = integer(time, KEY_NR_CELLS_ARFCN);
        }
        Integer arfcn = BandUtils.isValidNrArfcn(rawNrArfcn) ? rawNrArfcn : null;
        Integer rawNrPci = nr ? integer(time, KEY_NR_PCI) : null;
        Integer nrPci = BandUtils.isValidNrPci(rawNrPci) ? rawNrPci : null;
        Integer nrBand = nr ? positiveInt(time, KEY_NR_BAND) : null;
        Integer obsBeams = nr ? observedBeamCount(time) : null;

        return new CellContext(plmn, earfcn, pci, arfcn, nrPci, lteId, cellId,
                nrBand, obsBeams, AttributionStatus.EXACT, BandUtils.isValidNrPci(nrPci), null);
    }

    private Integer observedBeamCount(long time) {
        Object val = propertyValue(time, KEY_NR_BEAM_INDEX);
        if (val == null) return null;
        if (val.getClass().isArray()) {
            int len = Array.getLength(val);
            Set<Integer> distinct = new HashSet<>();
            for (int i = 0; i < len; i++) {
                Object el = Array.get(val, i);
                if (el instanceof Number) {
                    int b = ((Number) el).intValue();
                    if (b >= 0 && b < 64) distinct.add(b);
                }
            }
            return distinct.isEmpty() ? null : distinct.size();
        }
        if (val instanceof Number) {
            int b = ((Number) val).intValue();
            return (b >= 0 && b < 64) ? 1 : null;
        }
        return null;
    }

    private String plmn(long time, String mccKey, String mncKey) {
        Integer mcc = integer(time, mccKey);
        Integer mnc = integer(time, mncKey);
        if (mcc == null || mnc == null || mcc < 1 || mcc > 999 || mnc < 0 || mnc > 999) {
            return null;
        }
        return String.format(Locale.US, "%03d%02d", mcc, mnc);
    }

    private Integer positiveInt(long time, String key) {
        Integer v = integer(time, key);
        return (v != null && v > 0) ? v : null;
    }

    private Integer integer(long time, String key) {
        Number n = number(time, key);
        return n == null ? null : n.intValue();
    }

    private Number number(long time, String key) {
        Object value = propertyValue(time, key);
        if (value != null && value.getClass().isArray() && Array.getLength(value) > 0) {
            value = Array.get(value, 0);
        }
        return value instanceof Number ? (Number) value : null;
    }

    Long timestampMs(long time) {
        Object value = propertyValue(time, KEY_TIMESTAMP);
        return value instanceof Date ? ((Date) value).getTime() : null;
    }

    private Object propertyValue(long time, String key) {
        int base = module & ~0x0f;
        for (int i = -1; i <= 3; i++) {
            int index = i < 0 ? module : base + i;
            if (i >= 0 && index == module) continue;
            try {
                Object it = iterator(key, index, time);
                if (it == null) continue;
                Object value = host.value.invoke(it);
                if (value == null) {
                    host.prev.invoke(it);
                    if ((boolean) host.end.invoke(it)) continue;
                    value = host.value.invoke(it);
                }
                if (value != null && value.getClass().isArray() && Array.getLength(value) > 0) {
                    value = Array.get(value, 0);
                }
                if (value != null) return value;
            } catch (ReflectiveOperationException ignored) {
                // Optional property unavailable on this modem.
            }
        }
        return null;
    }

    private Object iterator(String key, int index, long time) throws ReflectiveOperationException {
        Object prop = host.getProperty.invoke(data, key, index);
        if (prop == null) return null;
        Object it = host.iterator.newInstance(prop);
        host.reverse.invoke(it, time);
        return (boolean) host.end.invoke(it) ? null : it;
    }

    Object messages(long time) throws ReflectiveOperationException {
        Object it = iterator(KEY_MSG_TITLE, module, time);
        for (int offset = 0; it == null && offset <= 3; offset++) {
            int index = (module & ~0x0f) + offset;
            if (index != module) it = iterator(KEY_MSG_TITLE, index, time);
        }
        return it;
    }

    private static final class NeighborSample {
        Integer arfcn;
        Integer pci;
        String cellId;
        boolean multipleCells;
    }

    private NeighborSample findUniqueFutureNrCamping(long msgKey) {
        NeighborSample result = new NeighborSample();
        if (msgKey < 0 || cursor <= msgKey || (cursor - msgKey) > NEIGHBOR_WINDOW_KEYS) {
            return result;
        }
        int base = module & ~0x0f;
        for (int i = -1; i <= 3; i++) {
            int index = i < 0 ? module : base + i;
            if (i >= 0 && index == module) continue;
            try {
                Object pciIt = iterator(KEY_NR_PCI, index, cursor);
                if (pciIt == null) continue;
                while (!(boolean) host.end.invoke(pciIt)) {
                    long k = (long) host.key.invoke(pciIt);
                    if (k <= msgKey) break;
                    Object raw = host.value.invoke(pciIt);
                    if (raw instanceof Number) {
                        int p = ((Number) raw).intValue();
                        if (BandUtils.isValidNrPci(p)) {
                            Integer a = readValidNrArfcnAt(k);
                            String cid = readNrCellIdAt(k);
                            if (result.pci == null) {
                                result.pci = p;
                                result.arfcn = a;
                                result.cellId = cid;
                            } else {
                                if (!Objects.equals(result.pci, p)
                                        || (a != null && result.arfcn != null && !BandUtils.isSameNrCarrier(result.arfcn, a))
                                        || (cid != null && result.cellId != null && !cid.equals(result.cellId))) {
                                    result.multipleCells = true;
                                    return result;
                                }
                                if (result.arfcn == null) result.arfcn = a;
                                if (result.cellId == null) result.cellId = cid;
                            }
                        }
                    }
                    host.prev.invoke(pciIt);
                }
                if (result.pci != null) return result;
            } catch (ReflectiveOperationException ignored) {
            }
        }
        return result;
    }

    private Integer readValidNrArfcnAt(long time) {
        Integer raw = integer(time, KEY_NR_ARFCN);
        if (!BandUtils.isValidNrArfcn(raw)) raw = integer(time, KEY_NR_CELLS_ARFCN);
        return BandUtils.isValidNrArfcn(raw) ? raw : null;
    }

    private String readNrCellIdAt(long time) {
        Number id = number(time, KEY_NR_ID);
        return (id != null && id.longValue() > 0) ? id.toString() : null;
    }

    CellContext forPacket(long msgKey, ParsedSignaling parsed, CellContext fallback) {
        String plmn = parsed.packetPlmn;
        if (plmn == null && fallback != null) plmn = fallback.plmn;
        if (plmn == null && parsed.isNrPacket) plmn = plmn(msgKey, KEY_NR_MCC, KEY_NR_MNC);
        if (plmn == null && parsed.isLtePacket) plmn = plmn(msgKey, KEY_LTE_MCC, KEY_LTE_MNC);

        CellContext dsCtx = context(msgKey, plmn, null, true, true);
        Integer lteEarfcn = dsCtx.lteEarfcn;
        Integer ltePci    = dsCtx.ltePci;
        Long lteEci       = dsCtx.lteEci;
        Integer nrArfcn   = dsCtx.nrArfcn;
        Integer nrPci     = dsCtx.nrPci;
        Integer nrBand    = dsCtx.nrServingBand != null ? dsCtx.nrServingBand : (fallback != null ? fallback.nrServingBand : null);
        Integer obsBeams  = dsCtx.nrObservedBeams != null ? dsCtx.nrObservedBeams : (fallback != null ? fallback.nrObservedBeams : null);
        AttributionStatus status = AttributionStatus.EXACT;
        boolean nrPciVerified = BandUtils.isValidNrPci(nrPci);
        // 1.3.0: NR Cell ID that NSG reported AT THIS MESSAGE (not at the cursor). Only used when the
        // session header exposes Cell IDs (SA), so stale NSA values are never attached.
        String dsNrCellId = (fallback != null && fallback.headerCellId != null && nrPci != null)
                ? readNrCellIdAt(msgKey) : null;

        // 1. Standalone LTE packet attribution with independent PCI & EARFCN validation
        if (parsed.isLtePacket && !parsed.isNrPacket) {
            if (parsed.packetPciInvalid) {
                Integer isolatedFreq = BandUtils.isValidLteEarfcn(parsed.packetFrequency)
                        ? parsed.packetFrequency : null;
                return new CellContext(plmn, isolatedFreq, null, null, null,
                        null, null, null, null,
                        AttributionStatus.CONFLICT_ISOLATED, false, null);
            }
            if (parsed.packetFrequency != null && BandUtils.isValidLteEarfcn(parsed.packetFrequency)) {
                if (lteEarfcn != null && !lteEarfcn.equals(parsed.packetFrequency)
                        && !BandUtils.isValidLtePci(parsed.packetPci)) {
                    return new CellContext(plmn, parsed.packetFrequency, null, null, null,
                            null, null, null, null,
                            AttributionStatus.CONFLICT_ISOLATED, false, null);
                }
                lteEarfcn = parsed.packetFrequency;
            }
            if (parsed.packetPci != null && BandUtils.isValidLtePci(parsed.packetPci)) {
                ltePci = parsed.packetPci;
            }
            if (parsed.packetCellIdNumeric != null) {
                lteEci = parsed.packetCellIdNumeric;
            }
            if (lteEarfcn == null && ltePci == null && fallback != null && !parsed.packetPciInvalid) {
                if (msgKey < 0 || cursor < 0 || Math.abs(msgKey - cursor) <= NEIGHBOR_WINDOW_KEYS) {
                    lteEarfcn = fallback.lteEarfcn;
                    ltePci = fallback.ltePci;
                    lteEci = fallback.lteEci;
                    status = AttributionStatus.FALLBACK_WINDOW;
                }
            }
            return new CellContext(plmn, lteEarfcn, ltePci, null, null, lteEci, null,
                    null, null, status, false, null);
        }

        // 2. EN-DC LTE outer packet header validation
        if (parsed.isLtePacket && parsed.isNrPacket) {
            if (parsed.packetPciInvalid) {
                lteEarfcn = null;
                ltePci = null;
                lteEci = null;
            } else if (parsed.packetPci != null && BandUtils.isValidLtePci(parsed.packetPci)) {
                ltePci = parsed.packetPci;
                if (parsed.packetFrequency != null && BandUtils.isValidLteEarfcn(parsed.packetFrequency)) {
                    lteEarfcn = parsed.packetFrequency;
                }
            }
        }

        // 3. NR attribution: handover / SCG target ALWAYS takes priority over source header
        if (parsed.targetNrPci != null && BandUtils.isValidNrPci(parsed.targetNrPci)) {
            nrPci = parsed.targetNrPci;
            nrPciVerified = true;
            status = AttributionStatus.TARGET;
            if (parsed.targetNrArfcn != null && BandUtils.isValidNrArfcn(parsed.targetNrArfcn)) {
                nrArfcn = parsed.targetNrArfcn;
            } else if (parsed.isNrPacket && !parsed.isLtePacket
                    && parsed.packetFrequency != null && BandUtils.isValidNrArfcn(parsed.packetFrequency)) {
                if (nrArfcn == null || !BandUtils.isSameNrCarrier(nrArfcn, parsed.packetFrequency)) {
                    nrArfcn = parsed.packetFrequency;
                }
            }
            return new CellContext(plmn, lteEarfcn, ltePci, nrArfcn, nrPci, lteEci, null,
                    nrBand, obsBeams, status, true, parsed.hoppingIdCandidate);
        }

        // 4. Reject invalid NR PCI (e.g. 65535) WITHOUT dropping valid header frequency or borrowing current cell!
        if (parsed.isNrPacket && !parsed.isLtePacket && parsed.packetPciInvalid) {
            Integer headerFreq = BandUtils.isValidNrArfcn(parsed.packetFrequency) ? parsed.packetFrequency : null;
            return new CellContext(plmn, null, null, headerFreq, null, null, null,
                    null, null, AttributionStatus.CONFLICT_ISOLATED, false, parsed.hoppingIdCandidate);
        }

        // 5. Valid NR header PCI & frequency attribution with inter-frequency isolation
        if (parsed.isNrPacket && !parsed.isLtePacket && parsed.packetPci != null) {
            boolean samePci = (nrPci != null && nrPci.equals(parsed.packetPci));
            nrPci = parsed.packetPci;
            nrPciVerified = true;
            if (parsed.packetFrequency != null && BandUtils.isValidNrArfcn(parsed.packetFrequency)) {
                if (nrArfcn == null || !samePci || !BandUtils.isSameNrCarrier(nrArfcn, parsed.packetFrequency)) {
                    nrArfcn = parsed.packetFrequency;
                }
            }
            String exactCellId = (dsNrCellId != null && samePci && dsCtx.nrArfcn != null
                    && BandUtils.isSameNrCarrier(dsCtx.nrArfcn, nrArfcn)) ? dsNrCellId : null;
            return new CellContext(plmn, lteEarfcn, ltePci, nrArfcn, nrPci, lteEci, exactCellId,
                    nrBand, obsBeams, AttributionStatus.EXACT, true, parsed.hoppingIdCandidate);
        }

        // 6. NR header has frequency but missing PCI -> isolate if frequency conflicts with serving carrier
        if (parsed.isNrPacket && !parsed.isLtePacket && parsed.packetFrequency != null
                && nrArfcn != null && !BandUtils.isSameNrCarrier(nrArfcn, parsed.packetFrequency)) {
            return new CellContext(plmn, null, null, parsed.packetFrequency, null, null, null,
                    null, null, AttributionStatus.CONFLICT_ISOLATED, false, parsed.hoppingIdCandidate);
        }

        // 7. No NR header PCI/freq at msgKey -> check future verified camping window + conditional hoppingId
        if ((nrArfcn == null || nrPci == null)) {
            NeighborSample future = findUniqueFutureNrCamping(msgKey);
            if (future.multipleCells) {
                return new CellContext(plmn, lteEarfcn, ltePci, null, null, lteEci, null,
                        null, null, AttributionStatus.UNATTRIBUTED, false, parsed.hoppingIdCandidate);
            }
            Integer candArfcn = future.arfcn != null ? future.arfcn
                    : (fallback != null && isWithinFallbackWindow(msgKey) ? fallback.nrArfcn : null);
            Integer candPci = future.pci != null ? future.pci
                    : (fallback != null && isWithinFallbackWindow(msgKey) ? fallback.nrPci : null);
            if (parsed.packetFrequency != null && candArfcn != null
                    && !BandUtils.isSameNrCarrier(parsed.packetFrequency, candArfcn)) {
                return new CellContext(plmn, null, null, parsed.packetFrequency, null, null, null,
                        null, null, AttributionStatus.CONFLICT_ISOLATED, false, parsed.hoppingIdCandidate);
            }
            if (candPci != null && candArfcn != null) {
                if (parsed.hoppingIdCandidate != null) {
                    if (!parsed.hoppingIdCandidate.equals(candPci)) {
                        return new CellContext(plmn, null, null, parsed.packetFrequency, null, null, null,
                                null, null, AttributionStatus.CONFLICT_ISOLATED, false, parsed.hoppingIdCandidate);
                    }
                    return new CellContext(plmn, lteEarfcn, ltePci, candArfcn, candPci, lteEci,
                            future.cellId != null ? future.cellId : (fallback != null ? fallback.headerCellId : null),
                            nrBand, obsBeams, AttributionStatus.HOPPING_CANDIDATE, true, parsed.hoppingIdCandidate);
                }
                return new CellContext(plmn, lteEarfcn, ltePci, candArfcn, candPci, lteEci,
                        future.cellId != null ? future.cellId : (fallback != null ? fallback.headerCellId : null),
                        nrBand, obsBeams, AttributionStatus.FALLBACK_WINDOW, true, null);
            }
            if (parsed.hoppingIdCandidate != null) {
                return new CellContext(plmn, null, null, parsed.packetFrequency, null, null, null,
                        null, null, AttributionStatus.UNATTRIBUTED, false, parsed.hoppingIdCandidate);
            }
        }

        if (lteEarfcn == null && ltePci == null && nrArfcn == null && nrPci == null && fallback != null) {
            if (isWithinFallbackWindow(msgKey)) {
                return new CellContext(
                        (plmn != null && !plmn.isEmpty()) ? plmn : fallback.plmn,
                        fallback.lteEarfcn, fallback.ltePci, fallback.nrArfcn, fallback.nrPci,
                        fallback.lteEci, fallback.headerCellId,
                        fallback.nrServingBand, fallback.nrObservedBeams,
                        AttributionStatus.FALLBACK_WINDOW, BandUtils.isValidNrPci(fallback.nrPci),
                        parsed.hoppingIdCandidate);
            }
        }

        String servingCellId = (dsNrCellId != null && Objects.equals(nrPci, dsCtx.nrPci)
                && Objects.equals(nrArfcn, dsCtx.nrArfcn)) ? dsNrCellId : null;
        return new CellContext(plmn, lteEarfcn, ltePci, nrArfcn, nrPci, lteEci, servingCellId,
                nrBand, obsBeams, status, nrPciVerified, parsed.hoppingIdCandidate);
    }

    private boolean isWithinFallbackWindow(long msgKey) {
        return msgKey < 0 || cursor < 0 || (cursor >= msgKey && (cursor - msgKey) <= NEIGHBOR_WINDOW_KEYS);
    }
}
