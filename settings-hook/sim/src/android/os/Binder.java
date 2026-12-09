package android.os;
public class Binder implements IBinder {
    public static int callingPid = 2166;
    public static int identityCleared;
    public static int getCallingPid() { return callingPid; }
    public static long clearCallingIdentity() { identityCleared++; return 42L; }
    public static void restoreCallingIdentity(long token) { identityCleared--; }
}
