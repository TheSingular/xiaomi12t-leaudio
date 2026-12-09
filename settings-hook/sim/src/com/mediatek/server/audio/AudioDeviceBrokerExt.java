package com.mediatek.server.audio;
import android.os.IBinder;
import java.util.ArrayList;
import java.util.List;
/** Simulation: session clients are kept as (callback, pid) pairs, as the stock code registers them. */
public class AudioDeviceBrokerExt {
    private final BtHelperExt mBtHelperExt = new BtHelperExt();
    public final List<Object[]> clients = new ArrayList<>();
    public boolean recordingIdle = true;
    /** When set, replaces {@link #recordingIdle}: the stock code asks the broker. */
    public java.util.function.BooleanSupplier idle;
    public boolean sessionOn;
    public int stopCalls;
    public String lastEventSource;
    public boolean failStop;

    public void setOldVendor(boolean old) { mBtHelperExt.oldVendor = old; }
    void register(IBinder cb, int pid) { clients.removeIf(c -> (int) c[1] == pid); clients.add(new Object[] {cb, pid}); sessionOn = true; }
    private boolean isBleRecordingIdle() { return idle != null ? idle.getAsBoolean() : recordingIdle; }
    boolean stopBluetoothLeCgForClient(IBinder cb, int pid, String eventSource) {
        stopCalls++;
        lastEventSource = eventSource;
        if (failStop) throw new IllegalStateException("simulated failure");
        boolean found = clients.removeIf(c -> c[0] == cb || (int) c[1] == pid);
        if (!found) return false;
        sessionOn = false;
        return true;
    }
}
