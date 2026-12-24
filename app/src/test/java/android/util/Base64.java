package android.util;

/** نسخة للاختبارات بس: android.util.Base64 في اختبارات الوحدة بترجّع null (returnDefaultValues)، فاختبارات روابط المشاركة كانت بتقع. */
public final class Base64 {
    public static final int DEFAULT = 0, NO_PADDING = 1, NO_WRAP = 2, CRLF = 4, URL_SAFE = 8, NO_CLOSE = 16;

    private static java.util.Base64.Encoder enc(int f) {
        java.util.Base64.Encoder e = (f & URL_SAFE) != 0 ? java.util.Base64.getUrlEncoder() : java.util.Base64.getEncoder();
        return (f & NO_PADDING) != 0 ? e.withoutPadding() : e;
    }

    public static byte[] encode(byte[] in, int f) {
        String s = enc(f).encodeToString(in);
        if ((f & NO_WRAP) != 0) return s.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        String nl = (f & CRLF) != 0 ? "\r\n" : "\n";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i += 76) b.append(s, i, Math.min(s.length(), i + 76)).append(nl);
        return b.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    }

    public static String encodeToString(byte[] in, int f) { return new String(encode(in, f), java.nio.charset.StandardCharsets.US_ASCII); }

    public static byte[] decode(String s, int f) {
        String t = s.replaceAll("\\s", "");
        if ((f & URL_SAFE) != 0) return java.util.Base64.getUrlDecoder().decode(t);
        return java.util.Base64.getDecoder().decode(t);
    }

    public static byte[] decode(byte[] in, int f) { return decode(new String(in, java.nio.charset.StandardCharsets.US_ASCII), f); }

    private Base64() {}
}
