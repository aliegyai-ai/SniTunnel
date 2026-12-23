package android.content.res;
import java.io.*;
/** ملفات assets من المجلدات اللي في lab.assets (مفصولة بـ :) */
public final class AssetManager implements AutoCloseable {
    private static File find(String n) throws IOException {
        for (String d : System.getProperty("lab.assets").split(":")) { File f = new File(d, n); if (f.exists()) return f; }
        throw new FileNotFoundException(n);
    }
    public InputStream open(String n) throws IOException { return new FileInputStream(find(n)); }
    public InputStream open(String n, int mode) throws IOException { return open(n); }
    public String[] list(String n) throws IOException { String[] l = find(n).list(); return l == null ? new String[0] : l; }
    public void close() {}
}
