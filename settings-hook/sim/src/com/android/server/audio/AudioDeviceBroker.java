package com.android.server.audio;

import android.media.AudioDeviceInfo;
import android.os.Binder;
import android.os.IBinder;

import java.util.ArrayList;
import java.util.List;

/**
 * Model of the recording bookkeeping in the audio service's device broker, written for this
 * simulation. It is not the firmware's code. It reproduces the behaviour that the project README
 * describes and that {@code RecordStopHook} has to cope with.
 *
 * <p>The members the hook looks up by reflection carry the stock names: the two recorder lists
 * and {@link #handleRecordingConfigurationChanged}. Everything else belongs to the simulation.
 * Calls into MediaTek's extension go through {@link Extension}, which the simulation routes
 * through the hooks, as calls into another jar are on the phone.
 *
 * <p>Behaviour that is modelled:
 * <ul>
 *   <li>An app that starts to record from an LE Audio headset is put on one of two lists,
 *       chosen by the sample rate of its recorder. On an old vendor image this also starts a
 *       call session through the extension.</li>
 *   <li>A stop takes the app off the list that the rate of the stop event points to, which
 *       need not be the list the app is on.</li>
 *   <li>When the last recorder has stopped and no app holds a call mode, the session should
 *       end. On the phone the lookup of the session's client fails, so all that happens is a
 *       "session off" notice to the extension. That notice is what the hook waits for.</li>
 *   <li>A recorder that moves from the headset to another device is treated as stopped.</li>
 * </ul>
 */
public class AudioDeviceBroker {
    /** The two calls into MediaTek's extension that the hooks intercept. */
    public interface Extension {
        void startBluetoothLeCgForRecord(IBinder cb, int uid, int sampleRate) throws Throwable;
        void notifyCgState(boolean on) throws Throwable;
    }

    /** AudioManager.RECORD_CONFIG_EVENT_STOP and RECORD_CONFIG_EVENT_UPDATE. */
    private static final int EVENT_STOP = 1;
    private static final int EVENT_UPDATE = 2;
    /** From this sample rate on a recorder counts as "HD". */
    private static final int HD_SAMPLE_RATE = 48000;

    // Read by the hook: the uids of the apps that record from the headset.
    private List<Integer> mSampleRateHD = new ArrayList<>();
    private List<Integer> mSampleRateNormal = new ArrayList<>();

    // Simulated environment, set by the scenarios.
    public Extension extension;
    public boolean oldVendor = true;
    /** Whether an app holds a call or communication audio mode. */
    public boolean inCommunication;
    public boolean failRecordingEvent;

    // Checked by the scenarios.
    /** How often a stop reached the branch that ends nothing. */
    public int deadBranches;
    /** How often a stop left the session alone because it was still needed. */
    public int keptForOthers;

    public List<Integer> normal() { return mSampleRateNormal; }
    public List<Integer> hd() { return mSampleRateHD; }
    public boolean idle() { return mSampleRateHD.isEmpty() && mSampleRateNormal.isEmpty(); }

    void handleRecordingConfigurationChanged(int event, int sampleRate, int uid,
            AudioDeviceInfo deviceInfo) {
        if (failRecordingEvent) throw new IllegalStateException("simulated failure");
        if (event == EVENT_STOP) {
            recorderStopped(uid, sampleRate);
        } else if (event == EVENT_UPDATE) {
            if (deviceInfo.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                recorderOnHeadset(uid, sampleRate);
            } else {
                recorderStopped(uid, sampleRate);
            }
        }
    }

    private void recorderOnHeadset(int uid, int sampleRate) {
        if (isListed(uid)) return;
        if (oldVendor) {
            IBinder callback = new Binder();
            callExtension(() -> extension.startBluetoothLeCgForRecord(callback, uid, sampleRate));
        }
        listFor(sampleRate).add(uid);
    }

    private void recorderStopped(int uid, int sampleRate) {
        if (!isListed(uid)) return;
        listFor(sampleRate).remove(Integer.valueOf(uid));
        if (idle() && !inCommunication) {
            deadBranches++;
            callExtension(() -> extension.notifyCgState(false));
        } else {
            keptForOthers++;
        }
    }

    private boolean isListed(int uid) {
        return mSampleRateHD.contains(uid) || mSampleRateNormal.contains(uid);
    }

    private List<Integer> listFor(int sampleRate) {
        return sampleRate >= HD_SAMPLE_RATE ? mSampleRateHD : mSampleRateNormal;
    }

    private interface ExtensionCall {
        void run() throws Throwable;
    }

    /** The extension's methods declare no checked exceptions on the phone. */
    private static void callExtension(ExtensionCall call) {
        try {
            call.run();
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }
}
