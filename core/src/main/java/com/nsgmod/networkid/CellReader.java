package com.nsgmod.networkid;

import com.nsgmod.networkid.NetworkIdEngine.CellContext;
import com.nsgmod.networkid.SignalingParser.ParsedSignaling;

import java.lang.reflect.Array;
import java.util.Date;
import java.util.Locale;

/** One read-only sample of the selected NSG module. Never query a different SIM. */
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

    private static final String KEY_NR_ID = "NR5G::Serving_Cell::NR_CellID";
    private static final String KEY_RAT = "Common::Radio::Radio_Technology_Mode";
    private static final String KEY_TIMESTAMP = "Common::Timestamp";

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
        Integer earfcn = lte ? integer(time, KEY_LTE_EARFCN) : null;
        Integer pci = lte ? integer(time, KEY_LTE_PCI) : null;
        Number eci = lte ? number(time, KEY_LTE_ECI) : null;
        Long lteId = eci != null && eci.longValue() > 0 ? eci.longValue() : null;
        Integer arfcn = nr ? integer(time, KEY_NR_ARFCN) : null;
        if (nr && arfcn == null) arfcn = integer(time, KEY_NR_CELLS_ARFCN);
        Integer nrPci = nr ? integer(time, KEY_NR_PCI) : null;
        return new CellContext(plmn, earfcn, pci, arfcn, nrPci, lteId, cellId);
    }

    private String plmn(long time, String mccKey, String mncKey) {
        Integer mcc = integer(time, mccKey);
        Integer mnc = integer(time, mncKey);
        if (mcc == null || mnc == null || mcc < 1 || mcc > 999 || mnc < 0 || mnc > 999)
            return null;
        return String.format(Locale.US, "%03d%02d", mcc, mnc);
    }

    private Integer integer(long time, String key) {
        Number n = number(time, key);
        return n == null ? null : n.intValue();
    }

    private Number number(long time, String key) {
        Object value = propertyValue(time, key);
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
                if (value != null && value.getClass().isArray() && Array.getLength(value) > 0)
                    value = Array.get(value, 0);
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

        // 1. LTE packet header attribution
        if (parsed.isLtePacket && parsed.packetPci != null) {
            ltePci = parsed.packetPci;
            if (parsed.packetFrequency != null && parsed.packetFrequency > 0) {
                lteEarfcn = parsed.packetFrequency;
            }
        }
        if (parsed.isLtePacket && !parsed.isNrPacket && parsed.packetCellIdNumeric != null) {
            lteEci = parsed.packetCellIdNumeric;
        }

        // 2. NR attribution: handover/SCG target takes priority over source packet header
        if (parsed.targetNrPci != null) {
            nrPci = parsed.targetNrPci;
            if (parsed.targetNrArfcn != null && parsed.targetNrArfcn > 0) {
                nrArfcn = parsed.targetNrArfcn;
            } else if (parsed.isNrPacket && !parsed.isLtePacket
                    && parsed.packetFrequency != null && parsed.packetFrequency > 0
                    && nrArfcn == null) {
                nrArfcn = parsed.packetFrequency;
            }
        } else if (parsed.isNrPacket && !parsed.isLtePacket && parsed.packetPci != null) {
            boolean samePci = (nrPci != null && nrPci.equals(parsed.packetPci));
            nrPci = parsed.packetPci;
            if (parsed.packetFrequency != null && parsed.packetFrequency > 0) {
                // Keep DataSource NR_ARFCN_SSB when PCI matches and frequency is within the
                // same carrier (<= 10500 on < 3 GHz 5 kHz raster e.g. 100 MHz n41, <= 4000 above);
                // adopt packetFrequency whenever PCI changed, nrArfcn is null, or band/carrier changed.
                int maxOffset = (nrArfcn != null && nrArfcn < 600000 && parsed.packetFrequency < 600000)
                        ? 10500
                        : 4000;
                if (nrArfcn == null || !samePci || Math.abs(nrArfcn - parsed.packetFrequency) > maxOffset) {
                    nrArfcn = parsed.packetFrequency;
                }
            }
        }

        if (lteEarfcn == null && ltePci == null && nrArfcn == null && nrPci == null && fallback != null) {
            if (msgKey < 0 || cursor < 0 || Math.abs(msgKey - cursor) <= 200L) {
                return new CellContext(
                        (plmn != null && !plmn.isEmpty()) ? plmn : fallback.plmn,
                        fallback.lteEarfcn, fallback.ltePci, fallback.nrArfcn, fallback.nrPci,
                        fallback.lteEci, fallback.headerCellId);
            }
        }

        return new CellContext(plmn, lteEarfcn, ltePci, nrArfcn, nrPci, lteEci, null);
    }
}
