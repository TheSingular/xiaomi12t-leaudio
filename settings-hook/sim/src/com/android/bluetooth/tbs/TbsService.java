package com.android.bluetooth.tbs;

import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.Intent;

import com.android.bluetooth.le_audio.LeAudioService;

/**
 * Model of the call-mode bookkeeping in the Bluetooth app's {@code TbsService}, written for this
 * simulation. It is not the firmware's code. Each method reproduces, in a few lines, the
 * behaviour that the project README describes and that {@code CallModeExitHook} has to cope with.
 *
 * <p>The members the hook looks up by reflection carry the stock names. Everything else belongs
 * to the simulation. The native LE Audio stack is reduced to two flags and two counters.
 *
 * <p>Behaviour that is modelled:
 * <ul>
 *   <li>A native call is started for one of three reasons (a modem call, a virtual call for a
 *       recording, voice recognition) and each start records its reason.</li>
 *   <li>The native stack keeps one flag for an ordinary call and a second one for state 128.
 *       A stop clears only the flag of the state it is given.</li>
 *   <li>Three paths give up a reason without stopping the native call: a virtual-call stop
 *       while Telecom lists a call, a disconnect while no device has its audio on, and the
 *       active device going away while no device has its audio on.</li>
 *   <li>A native call or stop without a live LE Audio client aborts the Bluetooth process on
 *       the phone. Here it is counted.</li>
 * </ul>
 */
public class TbsService {
    /** The state for which the native stack keeps its second flag. */
    private static final int RECORD_STATE = 128;
    /** Vendors up to this API level use the call-mode path that is modelled here. */
    private static final int LAST_OLD_VENDOR_LEVEL = 33;

    // Read by the hook: the reasons for a native call.
    public boolean mModemCallStarted;
    public boolean mVirtualCallStarted;
    public boolean mVoiceRecognitionStarted;
    // Read by the hook: the calls Telecom lists, as last reported.
    public int mNumActiveCalls;
    public int mNumHeldCalls;
    // Read by the hook: set by every native stop, cleared by every native start.
    public boolean mNativeCallStop;
    // Used by the hook after it has stopped a call.
    public final TbsGeneric mTbsGeneric = new TbsGeneric();

    // Simulated environment, set by the scenarios.
    /** Whether a connected device is in the "audio on" state. */
    public boolean audioOn;
    /** The vendor image's first API level; the test phone reports 31. */
    public int firstApiLevel = 31;

    // Simulated native stack, checked by the scenarios.
    public static boolean nativeInCall;
    public static boolean nativeInRecord;
    public static int nativeStops;
    public static int nativeAborts;

    /** Set when the last listed call has been removed; the next disconnect belongs to it. */
    private boolean lastCallRemoved;

    public boolean isVendorLessAndEqualThenT() {
        return firstApiLevel <= LAST_OLD_VENDOR_LEVEL;
    }

    public void callStart(int state) {
        mNativeCallStop = false;
        if (nativeClientMissing()) return;
        if (state == RECORD_STATE) {
            nativeInRecord = true;
        } else {
            nativeInCall = true;
        }
    }

    public void callStop(int state) {
        mNativeCallStop = true;
        nativeStops++;
        if (nativeClientMissing()) return;
        if (state == RECORD_STATE) {
            nativeInRecord = false;
        } else {
            nativeInCall = false;
        }
    }

    /** A virtual call, which the audio service requests when an app records from the headset. */
    public boolean startIsoUsingVirtualVoiceCall(int state) {
        callStart(state);
        mVirtualCallStarted = true;
        return true;
    }

    public boolean stopIsoUsingVirtualVoiceCall(int state) {
        mVirtualCallStarted = false;
        if (callListed()) return false; // Skipped, and nothing completes it later.
        stopNativeCall(state);
        return true;
    }

    /** A modem call takes the headset. */
    public boolean connectAudio() {
        mModemCallStarted = true;
        callStart(0);
        return true;
    }

    public boolean disconnectAudio() {
        mModemCallStarted = false;
        if (lastCallRemoved) {
            lastCallRemoved = false;
            if (callListed()) return false; // Another call arrived in the meantime.
        }
        if (!audioOn) return true; // The reason is gone, the native call is not.
        stopNativeCall(0);
        return true;
    }

    public boolean startVoiceRecognition(BluetoothDevice device) {
        mVoiceRecognitionStarted = true;
        callStart(0);
        return true;
    }

    public boolean stopVoiceRecognition(BluetoothDevice device) {
        if (mVoiceRecognitionStarted) callStop(0);
        mVoiceRecognitionStarted = false;
        return true;
    }

    public void phoneStateChanged(int numActive, int numHeld, int callState, String number,
            int type, String name) {
        mNumActiveCalls = numActive;
        mNumHeldCalls = numHeld;
    }

    /** Telecom removed a call. Called by the scenarios; the hook does not watch it. */
    public void callRemoved() {
        if (!callListed()) lastCallRemoved = true;
    }

    /** The service shuts down; the native stack goes with it. */
    public void stop() {
        mNativeCallStop = false;
        mModemCallStarted = false;
        mVirtualCallStarted = false;
        mVoiceRecognitionStarted = false;
        lastCallRemoved = false;
    }

    private boolean callListed() {
        return mNumActiveCalls + mNumHeldCalls > 0;
    }

    private void stopNativeCall(int state) {
        callStop(state);
        mTbsGeneric.handoverActiveDevice();
    }

    private static boolean nativeClientMissing() {
        if (LeAudioService.nativeClientExists) return false;
        nativeAborts++;
        return true;
    }

    /** Receives the change of the active LE Audio device; {@code intent.device} is the new one. */
    public class ActiveDeviceChangedReceiver {
        public void onReceive(Context context, Intent intent) {
            if (!isVendorLessAndEqualThenT() || intent.device != null) return;
            // The headset went away: both call reasons are dropped, the native call only
            // while a device still has its audio on.
            mModemCallStarted = false;
            mVirtualCallStarted = false;
            if (audioOn) stopNativeCall(0);
        }
    }
}
