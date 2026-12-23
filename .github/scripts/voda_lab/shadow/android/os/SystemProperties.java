package android.os;
public class SystemProperties {
    public static String get(String k) { return get(k, ""); }
    public static String get(String k, String d) { return k.equals("ro.build.version.release") ? "14" : k.equals("ro.build.version.sdk") ? "34" : d; }
    public static int getInt(String k, int d) { return k.equals("ro.build.version.sdk") ? 34 : d; }
    public static long getLong(String k, long d) { return d; }
    public static boolean getBoolean(String k, boolean d) { return d; }
    public static void set(String k, String v) {}
}
