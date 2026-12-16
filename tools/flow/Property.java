package com.qtrun.sys;

public final class Property {
    private final long key;
    private final Object value;

    Property(long key, Object value) {
        this.key = key;
        this.value = value;
    }

    public static final class Iterator {
        private final Property property;
        private boolean done;

        public Iterator(Property property) { this.property = property; }
        public void reverse(long time) { done = property.key > time; }
        public void prev() { done = true; }
        public boolean end() { return done; }
        public long key() { return property.key; }
        public Object value() { return done ? null : property.value; }
    }
}
