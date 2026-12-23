package android.net;
import java.net.*;
import javax.net.SocketFactory;
public class Network {
    public long getNetworkHandle() { return 4294967297L; }
    public SocketFactory getSocketFactory() { return SocketFactory.getDefault(); }
    public InetAddress[] getAllByName(String h) throws UnknownHostException { return InetAddress.getAllByName(h); }
    public InetAddress getByName(String h) throws UnknownHostException { return InetAddress.getByName(h); }
    public URLConnection openConnection(URL u) throws java.io.IOException { return u.openConnection(); }
    public URLConnection openConnection(URL u, java.net.Proxy p) throws java.io.IOException { return u.openConnection(p); }
    public void bindSocket(DatagramSocket s) {}
    public void bindSocket(Socket s) {}
    public void bindSocket(java.io.FileDescriptor s) {}
}
