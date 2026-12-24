package android.os;
public class Process { public static int myPid(){ return (int) ProcessHandle.current().pid(); } public static int myUid(){ return 0; }
 public static void killProcess(int p){ ProcessHandle.of(p).ifPresent(ProcessHandle::destroyForcibly); } }
