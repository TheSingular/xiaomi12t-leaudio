package io.github.thesingular.leaudiofix;

import static io.github.thesingular.leaudiofix.ModuleMain.TAG;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedInterface.Hooker;
import io.github.libxposed.api.XposedModule;

/**
 * Completes the exits from call mode that the Bluetooth app leaves half done.
 *
 * <p>On vendors at API level 33 or lower, MediaTek's LE Audio stack keeps a native "in call" flag.
 * While it is set, every stream uses the conversational configuration (32 kHz in both directions),
 * music included. {@code TbsService.callStart(int)} sets the flag and {@code callStop(int)} is the
 * only call that clears it. Each caller of {@code callStart} records why the call exists
 * ({@code mModemCallStarted}, {@code mVirtualCallStarted}, {@code mVoiceRecognitionStarted}).
 *
 * <p>Several paths clear the reason without calling {@code callStop}:
 * <ul>
 *   <li>{@code stopIsoUsingVirtualVoiceCall} returns early while Telecom still lists a call, and
 *       nothing finishes the stop when that call goes away;</li>
 *   <li>the active-device receiver clears both call flags when the headset goes away, but stops
 *       the native call only if a device is still in the "audio on" state, which is no longer the
 *       case once the headset has disconnected;</li>
 *   <li>{@code disconnectAudio} has the same "audio on" condition.</li>
 * </ul>
 * The native flag then outlives the call, and the headset stays on the call configuration until
 * Bluetooth restarts.
 *
 * <p>This hook checks after each of those paths. If a native call was started, was not stopped,
 * has no reason left and Telecom lists no call, the hook calls {@code callStop} and restores the
 * previously active devices, as the stock stop path does. The stock start methods run under a lock
 * that the check also takes, so a check cannot run between {@code callStart} and the assignment
 * of the reason flag.
 */
final class CallModeExitHook {
    private static final String TBS_SERVICE = "com.android.bluetooth.tbs.TbsService";
    private static final String DEVICE_RECEIVER = TBS_SERVICE + "$ActiveDeviceChangedReceiver";
    private static final String LE_AUDIO_SERVICE = "com.android.bluetooth.le_audio.LeAudioService";
    private static final String ADAPTER_SERVICE = "com.android.bluetooth.btservice.AdapterService";

    /** The state value for which the native stack keeps a separate "recording" flag. */
    private static final int RECORD_STATE = 128;
    /** Lets a burst of state changes settle before the check runs. */
    private static final long SETTLE_MS = 500;

    private final XposedModule module;
    private final ClassLoader classLoader;
    /** Held by the stock start methods and by the check, so the two never interleave. */
    private final Object startLock = new Object();
    private final Runnable check = this::completeExit;

    private Field modemCall;
    private Field virtualCall;
    private Field voiceRecognition;
    private Field activeCalls;
    private Field heldCalls;
    private Field nativeCallStopped;
    private Field generic;
    private Field receiverOwner;
    private Field leAudioNativeReady;
    private Method callStop;
    private Method handover;
    private Method oldVendor;
    private Method getLeAudioService;
    private Method getAdapterService;
    private Method getAdapterState;
    private Handler worker;

    private volatile Object service;
    /** A hook has seen a reason for a native call since the last completed stop. */
    private volatile boolean reasonSeen;
    /**
     * A native call was started with {@link #RECORD_STATE} and not stopped with it. The stock
     * {@code mNativeCallStop} cannot tell this: it is one flag for the two native ones, and the
     * audio service ends such a session with a plain stop.
     */
    private volatile boolean recordOpen;

    CallModeExitHook(XposedModule module, ClassLoader classLoader) {
        this.module = module;
        this.classLoader = classLoader;
    }

    void install() throws ReflectiveOperationException {
        Class<?> tbs = classLoader.loadClass(TBS_SERVICE);
        modemCall = accessible(tbs, "mModemCallStarted");
        virtualCall = accessible(tbs, "mVirtualCallStarted");
        voiceRecognition = accessible(tbs, "mVoiceRecognitionStarted");
        activeCalls = accessible(tbs, "mNumActiveCalls");
        heldCalls = accessible(tbs, "mNumHeldCalls");
        nativeCallStopped = accessible(tbs, "mNativeCallStop");
        generic = accessible(tbs, "mTbsGeneric");
        handover = generic.getType().getMethod("handoverActiveDevice");
        callStop = tbs.getMethod("callStop", int.class);
        oldVendor = tbs.getMethod("isVendorLessAndEqualThenT");

        Class<?> receiver = classLoader.loadClass(DEVICE_RECEIVER);
        receiverOwner = accessible(receiver, "this$0");

        Class<?> leAudio = classLoader.loadClass(LE_AUDIO_SERVICE);
        getLeAudioService = leAudio.getMethod("getLeAudioService");
        leAudioNativeReady = accessible(leAudio, "mLeAudioNativeIsInitialized");
        Class<?> adapter = classLoader.loadClass(ADAPTER_SERVICE);
        getAdapterService = adapter.getMethod("getAdapterService");
        getAdapterState = adapter.getMethod("getState");

        HandlerThread thread = new HandlerThread("LeAudioFix-call");
        thread.start();
        worker = new Handler(thread.getLooper());

        // The three callers of callStart(). Each one runs under the lock.
        intercept(tbs.getMethod("startIsoUsingVirtualVoiceCall", int.class), chain -> {
            synchronized (startLock) {
                Object result = chain.proceed();
                reasonSeen = true;
                if (isRecordState(chain.getArg(0))) recordOpen = true;
                return result;
            }
        });
        Hooker start = chain -> {
            synchronized (startLock) {
                Object result = chain.proceed();
                reasonSeen = true;
                return result;
            }
        };
        intercept(tbs.getMethod("connectAudio"), start);
        intercept(tbs.getMethod("startVoiceRecognition", BluetoothDevice.class), start);

        // The paths that can clear the reason for a call, or the last listed call.
        intercept(tbs.getMethod("stopIsoUsingVirtualVoiceCall", int.class), chain -> {
            Object tbsService = chain.getThisObject();
            noteReason(tbsService);
            Object result = chain.proceed();
            if (Boolean.FALSE.equals(result)) {
                module.log(Log.INFO, TAG, "The stack skipped a virtual-call stop because a call is"
                        + " still listed; it will be completed when the call list is empty");
            } else if (isRecordState(chain.getArg(0))) {
                recordOpen = false; // The stock code stopped the native call with this state.
            }
            scheduleCheck(tbsService);
            return result;
        });
        Hooker thenCheck = chain -> {
            Object tbsService = chain.getThisObject();
            noteReason(tbsService);
            Object result = chain.proceed();
            scheduleCheck(tbsService);
            return result;
        };
        intercept(tbs.getMethod("disconnectAudio"), thenCheck);
        intercept(tbs.getMethod("stopVoiceRecognition", BluetoothDevice.class), thenCheck);
        intercept(tbs.getMethod("phoneStateChanged", int.class, int.class, int.class,
                String.class, int.class, String.class), thenCheck);
        intercept(receiver.getMethod("onReceive", Context.class, Intent.class), chain -> {
            Object tbsService = ownerOf(chain.getThisObject());
            noteReason(tbsService);
            Object result = chain.proceed();
            scheduleCheck(tbsService);
            return result;
        });

        // The native stack is torn down with the service, and its flag with it.
        intercept(tbs.getMethod("stop"), chain -> {
            Object result = chain.proceed();
            forget();
            return result;
        });
        module.log(Log.INFO, TAG, "Ready; call-mode exits that the stack skips will be completed");
    }

    private void intercept(Method method, Hooker hooker) {
        module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(hooker);
    }

    private static Field accessible(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private Object ownerOf(Object receiver) {
        try {
            return receiverOwner.get(receiver);
        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "Could not find the call service of the receiver", t);
            return null;
        }
    }

    /** Remembers that a native call has a reason, before a stock method gets to clear it. */
    private void noteReason(Object tbsService) {
        if (tbsService == null) return;
        try {
            if (hasReason(tbsService)) reasonSeen = true;
        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "Could not read the call state", t);
        }
    }

    private boolean hasReason(Object tbsService) throws IllegalAccessException {
        return modemCall.getBoolean(tbsService) || virtualCall.getBoolean(tbsService)
                || voiceRecognition.getBoolean(tbsService);
    }

    private static boolean isRecordState(Object state) {
        return Integer.valueOf(RECORD_STATE).equals(state);
    }

    private void scheduleCheck(Object tbsService) {
        if (tbsService == null || (!reasonSeen && !recordOpen)) return;
        service = tbsService;
        worker.removeCallbacks(check);
        worker.postDelayed(check, SETTLE_MS);
    }

    private void forget() {
        worker.removeCallbacks(check);
        service = null;
        reasonSeen = false;
        recordOpen = false;
    }

    /** Stops a native call that was started, not stopped, and has no reason left. */
    private void completeExit() {
        Object tbsService = service;
        if (tbsService == null) return;
        try {
            synchronized (startLock) {
                // Read before any stop below: every stop sets the stock flag.
                boolean callOpen = reasonSeen && !nativeCallStopped.getBoolean(tbsService);
                if (!callOpen) reasonSeen = false; // The stock code stopped the call itself.
                if (!callOpen && !recordOpen) return;
                // Still needed. The event that ends the need leads to another check.
                if (hasReason(tbsService)) return;
                if (activeCalls.getInt(tbsService) + heldCalls.getInt(tbsService) > 0) return;
                if (!Boolean.TRUE.equals(oldVendor.invoke(tbsService))) return;
                // A native stop without a running LE Audio client aborts the Bluetooth process.
                // When Bluetooth is turning off, the native flags go away with the client.
                if (!nativeClientRunning()) return;
                if (recordOpen) {
                    callStop.invoke(tbsService, RECORD_STATE);
                    recordOpen = false;
                }
                if (callOpen) {
                    callStop.invoke(tbsService, 0);
                    reasonSeen = false;
                }
            }
            handover.invoke(generic.get(tbsService));
            module.log(Log.INFO, TAG, "Completed a call-mode exit: native call flag cleared");
        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "Could not complete the call-mode exit", t);
        }
    }

    private boolean nativeClientRunning() throws ReflectiveOperationException {
        Object adapter = getAdapterService.invoke(null);
        if (adapter == null) return false;
        if (!Integer.valueOf(BluetoothAdapter.STATE_ON).equals(getAdapterState.invoke(adapter))) {
            return false;
        }
        Object leAudio = getLeAudioService.invoke(null);
        return leAudio != null && leAudioNativeReady.getBoolean(leAudio);
    }
}
