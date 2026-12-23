package android.net;
public class ConnectivityManager {
    public static final int TYPE_MOBILE = 0, TYPE_WIFI = 1;
    private static final Network NET = new Network();
    public Network[] getAllNetworks() { return new Network[]{NET}; }
    public Network getActiveNetwork() { return NET; }
    public NetworkCapabilities getNetworkCapabilities(Network n) { return new NetworkCapabilities(); }
    public LinkProperties getLinkProperties(Network n) { return null; }
    public boolean isActiveNetworkMetered() { return !NetworkCapabilities.WIFI; }
    public boolean bindProcessToNetwork(Network n) { return true; }
    public Network getBoundNetworkForProcess() { return null; }
    public void registerNetworkCallback(NetworkRequest r, NetworkCallback c) {}
    public void registerDefaultNetworkCallback(NetworkCallback c) {}
    public void unregisterNetworkCallback(NetworkCallback c) {}
    public static class NetworkCallback {
        public void onAvailable(Network n) {}
        public void onLost(Network n) {}
        public void onCapabilitiesChanged(Network n, NetworkCapabilities c) {}
        public void onLinkPropertiesChanged(Network n, LinkProperties c) {}
    }
}
