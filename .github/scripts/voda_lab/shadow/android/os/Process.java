package android.os;
public class Process {
    public static final int THREAD_PRIORITY_BACKGROUND = 10, THREAD_PRIORITY_DEFAULT = 0;
    public static int myPid() { return (int) ProcessHandle.current().pid(); }
    public static int myUid() { return 10123; }
    public static int myTid() { return (int) Thread.currentThread().threadId(); }
    public static void setThreadPriority(int p) {}
    public static void setThreadPriority(int t, int p) {}
    public static void killProcess(int pid) { ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly); }
    public static void sendSignal(int pid, int sig) {
        try { new ProcessBuilder("kill", "-" + sig, "" + pid).start().waitFor(); } catch (Exception ignored) {}
    }
}
