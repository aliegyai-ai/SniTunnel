package android.net.wifi;
public class WifiInfo {
    private static final WifiInfo I = new WifiInfo();
    static WifiInfo lab() { return "wifi".equals(System.getProperty("lab.net")) ? I : null; }
    public String getSSID() { return "\"lab-wifi\""; }
    public String getBSSID() { return "02:00:00:00:00:01"; }
    public int getRssi() { return -55; }
    public int getLinkSpeed() { return 144; }
    public int getFrequency() { return 5180; }
}
