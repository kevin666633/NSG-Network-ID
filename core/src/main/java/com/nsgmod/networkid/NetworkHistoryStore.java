package com.nsgmod.networkid;

import com.nsgmod.networkid.NetworkIdEngine.CellContext;
import com.nsgmod.networkid.NetworkIdEngine.ResultSnapshot;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Minimal, bounded, one-way local identification history store.
 * Deduplicates consecutive entries unless cell identity or substantive result changes.
 * Never feeds historical conclusions back into current scoring.
 */
public final class NetworkHistoryStore {

    public static final int MAX_ENTRIES = 100;
    public static final long MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L;

    public enum ModeFilter {
        ALL,
        LIVE,
        REPLAY
    }

    public static final class HistoryEntry {
        public final long timestampMs;
        public final boolean live;
        public final String rat;
        public final Integer arfcn;
        public final Integer pci;
        public final String lteVendor;
        public final String nrVendor;
        public final String confidence;
        public final String completeness;
        public final String features;
        public final String ruleVersion;

        public HistoryEntry(long timestampMs, boolean live, String rat, Integer arfcn, Integer pci,
                            String lteVendor, String nrVendor, String confidence,
                            String completeness, String features, String ruleVersion) {
            this.timestampMs = timestampMs;
            this.live = live;
            this.rat = rat == null ? "" : rat;
            this.arfcn = arfcn;
            this.pci = pci;
            this.lteVendor = lteVendor;
            this.nrVendor = nrVendor;
            this.confidence = confidence == null ? "未识别" : confidence;
            this.completeness = completeness == null ? "" : completeness;
            this.features = features == null ? "" : features;
            this.ruleVersion = ruleVersion == null ? VendorRules.RULE_VERSION : ruleVersion;
        }

        boolean sameDecisionAs(HistoryEntry o) {
            if (o == null) return false;
            return live == o.live
                    && Objects.equals(rat, o.rat)
                    && Objects.equals(arfcn, o.arfcn)
                    && Objects.equals(pci, o.pci)
                    && Objects.equals(lteVendor, o.lteVendor)
                    && Objects.equals(nrVendor, o.nrVendor)
                    && Objects.equals(confidence, o.confidence)
                    && Objects.equals(completeness, o.completeness)
                    && Objects.equals(features, o.features);
        }

        public String formatDisplayLine() {
            String timeStr = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
                    .format(new Date(timestampMs));
            StringBuilder sb = new StringBuilder();
            sb.append('[').append(timeStr).append("] ");
            sb.append(live ? "实时" : "回放").append(" · ").append(rat.isEmpty() ? "未知制式" : rat);
            if (arfcn != null || pci != null) {
                sb.append(" (").append(arfcn != null ? arfcn : "-").append('/')
                        .append(pci != null ? pci : "-").append(')');
            }
            sb.append('\n');
            if (lteVendor != null && !NetworkIdEngine.isNrSaMode(rat)) {
                sb.append("  4G: ").append(lteVendor);
            }
            if (nrVendor != null && !NetworkIdEngine.isLteMode(rat)) {
                if (sb.charAt(sb.length() - 1) != '\n') sb.append(" | ");
                else sb.append("  ");
                sb.append("5G: ").append(nrVendor).append(" [").append(confidence).append(']');
            } else if (sb.charAt(sb.length() - 1) == '\n') {
                sb.append("  状态: ").append(completeness);
            }
            if (!features.isEmpty()) {
                sb.append(" | ").append(features);
            }
            return sb.toString();
        }

        String serializeLine() {
            return timestampMs + "\t"
                    + (live ? "1" : "0") + "\t"
                    + esc(rat) + "\t"
                    + (arfcn != null ? arfcn : "") + "\t"
                    + (pci != null ? pci : "") + "\t"
                    + esc(lteVendor) + "\t"
                    + esc(nrVendor) + "\t"
                    + esc(confidence) + "\t"
                    + esc(completeness) + "\t"
                    + esc(features) + "\t"
                    + esc(ruleVersion);
        }

        static HistoryEntry parseLine(String line) {
            if (line == null || line.isEmpty()) return null;
            String[] p = line.split("\t", -1);
            if (p.length < 10) return null;
            try {
                long ts = Long.parseLong(p[0]);
                boolean live = "1".equals(p[1]);
                String rat = unesc(p[2]);
                Integer arfcn = p[3].isEmpty() ? null : Integer.parseInt(p[3]);
                Integer pci = p[4].isEmpty() ? null : Integer.parseInt(p[4]);
                String lte = p[5].isEmpty() ? null : unesc(p[5]);
                String nr = p[6].isEmpty() ? null : unesc(p[6]);
                String conf = unesc(p[7]);
                String comp = unesc(p[8]);
                String feat = unesc(p[9]);
                String ver = p.length > 10 && !p[10].isEmpty() ? unesc(p[10]) : VendorRules.RULE_VERSION;
                return new HistoryEntry(ts, live, rat, arfcn, pci, lte, nr, conf, comp, feat, ver);
            } catch (NumberFormatException e) {
                return null;
            }
        }

        private static String esc(String s) {
            if (s == null) return "";
            return s.replace("\\", "\\\\").replace("\t", " ").replace("\n", " ").replace("\r", " ");
        }

        private static String unesc(String s) {
            return s == null ? "" : s.replace("\\\\", "\\");
        }
    }

    private final List<HistoryEntry> entries = new ArrayList<>();
    private boolean persistenceEnabled = true;

    public synchronized void setPersistenceEnabled(boolean enabled) {
        this.persistenceEnabled = enabled;
    }

    public synchronized boolean isPersistenceEnabled() {
        return persistenceEnabled;
    }

    public synchronized boolean record(ResultSnapshot snap, CellContext ctx, String rat,
                                       boolean isReplay, long nowMs) {
        if (snap == null) return false;
        boolean hasConclusion = snap.lteVendor != null || snap.nrVendor != null
                || snap.tddSlot != null || snap.dss != null || snap.scellDss != null;
        if (!hasConclusion) return false;

        boolean isLte = NetworkIdEngine.isLteMode(rat);
        Integer arfcn = ctx != null ? (isLte ? ctx.lteEarfcn : (ctx.nrArfcn != null ? ctx.nrArfcn : ctx.lteEarfcn)) : null;
        Integer pci = ctx != null ? (isLte ? ctx.ltePci : (ctx.nrPci != null ? ctx.nrPci : ctx.ltePci)) : null;

        List<String> feats = new ArrayList<>();
        if (snap.tddSlot != null) feats.add("TDD:" + snap.tddSlot);
        else if (snap.explicitFdd) feats.add("FDD");
        if (snap.shared != null) feats.add("共享:" + snap.shared);
        if (snap.dss != null) feats.add("DSS:" + snap.dss);
        if (snap.scellDss != null) feats.add(snap.scellDss);
        if (snap.hsr != null) feats.add("高铁:" + snap.hsr);
        if (snap.dl1024Qam != null) feats.add("1024QAM");
        if (snap.roamingShort != null) feats.add("漫游:" + snap.roamingShort);

        HistoryEntry next = new HistoryEntry(
                nowMs, !isReplay, rat, arfcn, pci,
                snap.lteVendor, snap.nrVendor,
                snap.confidenceLevel.label,
                snap.completenessState.label,
                String.join(" ", feats),
                snap.nrScoreBreakdown != null ? snap.nrScoreBreakdown.ruleVersion : VendorRules.RULE_VERSION);

        prune(nowMs);
        if (!entries.isEmpty() && entries.get(0).sameDecisionAs(next)) {
            return false;
        }
        entries.add(0, next);
        while (entries.size() > MAX_ENTRIES) {
            entries.remove(entries.size() - 1);
        }
        return true;
    }

    public synchronized void prune(long nowMs) {
        if (MAX_AGE_MS <= 0) return;
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (nowMs - entries.get(i).timestampMs > MAX_AGE_MS) {
                entries.remove(i);
            }
        }
    }

    public synchronized List<HistoryEntry> list(ModeFilter filter, long nowMs) {
        prune(nowMs);
        List<HistoryEntry> out = new ArrayList<>();
        for (HistoryEntry e : entries) {
            if (filter == ModeFilter.LIVE && !e.live) continue;
            if (filter == ModeFilter.REPLAY && e.live) continue;
            out.add(e);
        }
        return Collections.unmodifiableList(out);
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized void clear() {
        entries.clear();
    }

    public synchronized String exportSerialized() {
        if (!persistenceEnabled || entries.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(entries.get(i).serializeLine());
        }
        return sb.toString();
    }

    public synchronized void importSerialized(String raw, long nowMs) {
        entries.clear();
        if (!persistenceEnabled || raw == null || raw.isEmpty()) return;
        String[] lines = raw.split("\\r?\\n");
        for (String line : lines) {
            HistoryEntry e = HistoryEntry.parseLine(line);
            if (e != null && (nowMs - e.timestampMs <= MAX_AGE_MS)) {
                entries.add(e);
                if (entries.size() >= MAX_ENTRIES) break;
            }
        }
    }
}
