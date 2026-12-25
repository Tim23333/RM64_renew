package android.content;

/** Single integer used by the standalone online speed preference. */
public final class SharedPreferences {
    private Integer speed;
    public int getInt(String key, int fallback) {
        if (!"scroll-speed".equals(key)) throw new AssertionError(key);
        return speed == null ? fallback : speed;
    }
    public Editor edit() { return new Editor(); }
    public final class Editor {
        private int next;
        public Editor putInt(String key, int value) {
            if (!"scroll-speed".equals(key)) throw new AssertionError(key);
            next = value;
            return this;
        }
        public boolean commit() { speed = next; return true; }
    }
}
