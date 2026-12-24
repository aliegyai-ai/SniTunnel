package android.net;
public class ConnectivityManager { public static class NetworkCallback {}
 final Network n = new Network(100); final NetworkCapabilities c;
 public ConnectivityManager(){ c=new NetworkCapabilities(); try { for (int[] x : new int[][]{{1,1},{0,12},{0,16}}) NetworkCapabilities.class.getMethod(x[0]==1?"addTransportType":"addCapability",int.class).invoke(c,x[1]); } catch(Exception e){throw new RuntimeException(e);} }
 public Network[] getAllNetworks(){return new Network[]{n};} public NetworkCapabilities getNetworkCapabilities(Network x){return c;} public Network getActiveNetwork(){return n;} public LinkProperties getLinkProperties(Network x){return null;}
 public boolean isActiveNetworkMetered(){return false;} }
