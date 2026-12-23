package android.net;
/** شبكة واحدة شغّالة: داتا أو واي فاي حسب lab.net */
public final class NetworkCapabilities {
    public static final int TRANSPORT_CELLULAR = 0, TRANSPORT_WIFI = 1, TRANSPORT_ETHERNET = 3, TRANSPORT_VPN = 4;
    public static final int NET_CAPABILITY_NOT_METERED = 11, NET_CAPABILITY_INTERNET = 12, NET_CAPABILITY_NOT_VPN = 15, NET_CAPABILITY_VALIDATED = 16;
    static final boolean WIFI = "wifi".equals(System.getProperty("lab.net"));
    public boolean hasTransport(int t) { return t == (WIFI ? TRANSPORT_WIFI : TRANSPORT_CELLULAR); }
    public boolean hasCapability(int c) { return c != NET_CAPABILITY_NOT_METERED || WIFI; }
    public int getSignalStrength() { return -60; }
    public int getLinkDownstreamBandwidthKbps() { return 30000; }
    public int getLinkUpstreamBandwidthKbps() { return 10000; }
}
