package io.github.thesingular.leaudiofix;

import static io.github.thesingular.leaudiofix.ModuleMain.TAG;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * Keeps the phone reconnecting LE Audio earbuds in the background after a connection attempt
 * fails.
 *
 * <p>At a Bluetooth start the stack connects each bonded LE Audio device directly. When the
 * earbuds are not there (in their case, for example), the attempt times out after 30 seconds. On
 * this phone the native client then leaves the devices disconnected, without the background
 * connection it keeps for earbuds that drop out while connected. Earbuds taken out of the case
 * later are not connected; the headset falls back to advertising as a new device, and a manual
 * connection brings back one earbud only.
 *
 * <p>The stock code already has the call that arms background reconnection. When a device's LE
 * Audio connection policy is set to "allowed", {@code LeAudioService.setConnectionPolicy} calls
 * {@code setEnabledState(device, true)}, and the native client opens a background connection for
 * every disconnected member of the device's set. This hook makes that call after a failed attempt:
 * when the state machine's {@code Connecting} state learns that the stack has the device
 * disconnected. That covers a failed connection and the state machine's own 30-second timeout,
 * which feeds it the same event. A disconnect that the user asks for takes another path and is
 * left alone.
 *
 * <p>The call waits a second, so that the stack has finished with the failed attempt, and is made
 * only if Bluetooth is on, the native client is ready, the device is still disconnected and its LE
 * Audio connection policy is still "allowed".
 */
final class LeAudioReconnectHook {
    private static final String STATE_MACHINE =
            "com.android.bluetooth.le_audio.LeAudioStateMachine";
    private static final String CONNECTING = STATE_MACHINE + "$Connecting";
    private static final String ADAPTER_SERVICE = "com.android.bluetooth.btservice.AdapterService";

    /** {@code BluetoothProfile.STATE_DISCONNECTED}. */
    private static final int STATE_DISCONNECTED = 0;
    /** {@code BluetoothProfile.CONNECTION_POLICY_ALLOWED}. */
    private static final int POLICY_ALLOWED = 100;
    /** How long the stack gets to finish with a failed attempt before the call is made. */
    static final long SETTLE_MS = 1000;

    private final XposedModule module;
    private final ClassLoader classLoader;
    private final Map<Object, Runnable> pending = new HashMap<>();

    private Field machineOfState;
    private Field device;
    private Field service;
    private Field nativeReady;
    private Method connectionState;
    private Method connectionPolicy;
    private Method setEnabledState;
    private Method getAdapterService;
    private Method adapterState;
    private Handler worker;

    LeAudioReconnectHook(XposedModule module, ClassLoader classLoader) {
        this.module = module;
        this.classLoader = classLoader;
    }

    void install() throws ReflectiveOperationException {
        Class<?> machine = classLoader.loadClass(STATE_MACHINE);
        Class<?> connecting = classLoader.loadClass(CONNECTING);
        machineOfState = fieldOfType(connecting, machine);
        device = accessible(machine, "mDevice");
        service = accessible(machine, "mService");
        Class<?> leAudio = service.getType();
        nativeReady = accessible(leAudio, "mLeAudioNativeIsInitialized");
        connectionState = leAudio.getMethod("getConnectionState", BluetoothDevice.class);
        connectionPolicy = leAudio.getMethod("getConnectionPolicy", BluetoothDevice.class);
        setEnabledState = leAudio.getMethod("setEnabledState", BluetoothDevice.class,
                boolean.class);
        Class<?> adapter = classLoader.loadClass(ADAPTER_SERVICE);
        getAdapterService = adapter.getMethod("getAdapterService");
        adapterState = adapter.getMethod("getState");
        Method event = connecting.getDeclaredMethod("processConnectionEvent", int.class);

        HandlerThread thread = new HandlerThread("LeAudioFix-reconnect");
        thread.start();
        worker = new Handler(thread.getLooper());

        module.hook(event).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object result = chain.proceed();
            if (Integer.valueOf(STATE_DISCONNECTED).equals(chain.getArg(0))) {
                attemptFailed(chain.getThisObject());
            }
            return result;
        });
        module.log(Log.INFO, TAG, "Ready; LE Audio devices are reconnected in the background"
                + " after a failed connection attempt");
    }

    /** Schedules the call for the device of a {@code Connecting} state; one per device at a time. */
    private void attemptFailed(Object connectingState) {
        try {
            Object machine = machineOfState.get(connectingState);
            Object leAudio = service.get(machine);
            Object target = device.get(machine);
            if (leAudio == null || target == null) return;
            Runnable[] self = new Runnable[1];
            self[0] = () -> {
                synchronized (pending) {
                    if (pending.get(target) == self[0]) pending.remove(target);
                }
                rearm(leAudio, target);
            };
            Runnable previous;
            synchronized (pending) {
                previous = pending.put(target, self[0]);
            }
            if (previous != null) worker.removeCallbacks(previous);
            worker.postDelayed(self[0], SETTLE_MS);
        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "Could not read the device of a failed connection", t);
        }
    }

    private void rearm(Object leAudio, Object target) {
        try {
            Object adapter = getAdapterService.invoke(null);
            if (adapter == null || !Integer.valueOf(BluetoothAdapter.STATE_ON)
                    .equals(adapterState.invoke(adapter))) {
                return; // Bluetooth is going off; the next start tries again.
            }
            if (!Boolean.TRUE.equals(nativeReady.get(leAudio))) return;
            if (!Integer.valueOf(STATE_DISCONNECTED).equals(
                    connectionState.invoke(leAudio, target))) {
                return; // Connected or connecting again in the meantime.
            }
            if (!Integer.valueOf(POLICY_ALLOWED).equals(
                    connectionPolicy.invoke(leAudio, target))) {
                return; // LE Audio is not allowed for this device (switched off, or unpaired).
            }
            setEnabledState.invoke(leAudio, target, true);
            module.log(Log.INFO, TAG, "A connection attempt failed; background reconnection"
                    + " armed for " + shortName(target));
        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "Could not arm background reconnection", t);
        }
    }

    /** The last two bytes of the address, enough to tell earbuds apart in the log. */
    private static String shortName(Object target) {
        String address = ((BluetoothDevice) target).getAddress();
        if (address == null || address.length() < 5) return "a device";
        return "the device ending " + address.substring(address.length() - 5);
    }

    private static Field accessible(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    /** The field of an inner class that refers to its enclosing instance. */
    private static Field fieldOfType(Class<?> owner, Class<?> type) throws NoSuchFieldException {
        for (Field field : owner.getDeclaredFields()) {
            if (type.isAssignableFrom(field.getType())) {
                field.setAccessible(true);
                return field;
            }
        }
        throw new NoSuchFieldException(owner.getName() + " has no reference to " + type.getName());
    }
}
