package android.os;
import java.util.ArrayList;
import java.util.List;
/** Deterministic stand-in: tasks run when the simulation advances its clock. */
public class Handler {
    private static final List<Object[]> PENDING = new ArrayList<>();
    private static long now;
    public Handler(Looper looper) { }
    public final boolean postDelayed(Runnable r, long delayMs) {
        synchronized (PENDING) { PENDING.add(new Object[] {r, now + delayMs}); }
        return true;
    }
    public final void removeCallbacks(Runnable r) {
        synchronized (PENDING) { PENDING.removeIf(p -> p[0] == r); }
    }
    public static int pending() { synchronized (PENDING) { return PENDING.size(); } }
    public static void advance(long ms) {
        now += ms;
        while (true) {
            Runnable due = null;
            synchronized (PENDING) {
                for (Object[] p : PENDING) {
                    if ((long) p[1] <= now) { due = (Runnable) p[0]; PENDING.remove(p); break; }
                }
            }
            if (due == null) return;
            due.run();
        }
    }
    public static void reset() { synchronized (PENDING) { PENDING.clear(); } }
}
