package com.nsgmod.networkid;

import android.view.View;


import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;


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
}
