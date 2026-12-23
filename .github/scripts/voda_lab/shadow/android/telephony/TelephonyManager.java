package android.telephony;
public class TelephonyManager {
    public static final int NETWORK_TYPE_LTE = 13, NETWORK_TYPE_NR = 20;
    public String getNetworkOperatorName() { return "vodafone EG"; }
    public String getSimOperatorName() { return "vodafone EG"; }
    public int getDataNetworkType() { return NETWORK_TYPE_LTE; }
    public TelephonyManager createForSubscriptionId(int i) { return this; }
}
