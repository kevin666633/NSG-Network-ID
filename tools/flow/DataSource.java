package com.qtrun.sys;

import android.os.Looper;
import java.util.concurrent.atomic.AtomicInteger;

public final class DataSource {
    public static final String LTE =
            "deltaFList-PUCCH\n"
            + "  deltaF-PUCCH-Format1 : 0\n"
            + "  deltaF-PUCCH-Format1b : 3\n"
            + "  deltaF-PUCCH-Format2 : 1\n"
            + "  deltaF-PUCCH-Format2a : 2\n"
            + "  deltaF-PUCCH-Format2b : 2\n";

    public final AtomicInteger autoReads = new AtomicInteger();
    public final AtomicInteger messageReads = new AtomicInteger();
    public final AtomicInteger activePrints = new AtomicInteger();
    public volatile boolean wrongThread;
    public volatile boolean allowAuto = true;
    public volatile boolean concurrentPrint;
    public volatile long printDelayMs;
    public volatile String worker;
    public volatile int lastSim = -1;

    public Property getProperty(String name, int module) {
        if (Looper.myLooper() == Looper.getMainLooper()) wrongThread = true;
        if (name.equals("Common::Message::Message_Title")) {
            lastSim = module >> 4;
            messageReads.incrementAndGet();
            return module == 0 ? new Property(100, "System Information: sib2,sib3") : null;
        }
        switch (name) {
            case "Common::Radio::Radio_Technology_Mode": return new Property(1, 256);
            case "LTE::Serving_Cell::GUTI_MCC": return new Property(1, 460);
            case "LTE::Serving_Cell::GUTI_MNC": return new Property(1, 0);
            case "LTE::Serving_Cell::LTE_EARFCN_PCell_DL": return new Property(1, 1850);
            case "LTE::Serving_Cell::LTE_PCI_PCell": return new Property(1, 100);
            default: return null;
        }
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
            if (format == 0) {
                worker = Thread.currentThread().getName();
                if (Looper.myLooper() == Looper.getMainLooper()) wrongThread = true;
                autoReads.incrementAndGet();
                if (!allowAuto) return null;
            }
            return key == 100 ? LTE : null;
        } finally {
            activePrints.decrementAndGet();
        }
    }
}
