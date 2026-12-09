package io.github.thesingular.leaudiofix;

import static io.github.thesingular.leaudiofix.ModuleMain.TAG;

import android.bluetooth.BluetoothDevice;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * Completes the exits from low-latency ("game") mode that the Bluetooth app leaves half done.
 *
 * <p>{@code MiuiBluetoothLatencyMode.switchLatencyMode(false)} is the proper way out: it clears
 * {@code vendor.bluetooth.performance.game}, releases the PowerHAL lock taken for LE Audio
 * headsets, and then marks the mode as off. {@code ActiveDeviceChanged(null)} has a branch that
 * only marks the mode as off. The property then stays "true" for good, because nothing clears it
 * once the mode counts as off, and the LE Audio stack keeps choosing the game configuration.
 *
 * <p>This hook watches that method. When it is called without a device and turns the mode off,
 * the hook clears the properties and releases the lock, under the same monitor the Bluetooth app
 * uses for its own mode changes. It also clears the properties when the mode object is created,
 * since a new Bluetooth process cannot be in low-latency mode but inherits the old property.
 */
final class GameModeExitHook {
    private static final String LATENCY_MODE =
            "com.android.bluetooth.a2dp.MiuiBluetoothLatencyMode";
    private static final String PROPERTIES =
            "com.android.bluetooth.util.MiuiFrameworkCompat$SystemProperties";
    private static final String GAME = "vendor.bluetooth.performance.game";
    private static final String GAME_ULTRA = "vendor.bluetooth.performance.game_ultra";

    private final XposedModule module;
    private final ClassLoader classLoader;

    private Field switched;
    private Field powerHandle;
    private Field stateLock;
    private Method releasePowerLock;
    private Method setProperty;

    GameModeExitHook(XposedModule module, ClassLoader classLoader) {
        this.module = module;
        this.classLoader = classLoader;
    }

    void install() throws ReflectiveOperationException {
        Class<?> latencyMode = classLoader.loadClass(LATENCY_MODE);
        switched = latencyMode.getField("mIsLlSwitched");
        powerHandle = latencyMode.getField("mPowerHandle");
        stateLock = latencyMode.getField("mForegroundApp");
        releasePowerLock = latencyMode.getMethod("DisableGameMode");
        setProperty = classLoader.loadClass(PROPERTIES).getMethod("set", String.class, String.class);
        Method activeDeviceChanged =
                latencyMode.getMethod("ActiveDeviceChanged", BluetoothDevice.class);

        module.hook(activeDeviceChanged).setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    Object latency = chain.getThisObject();
                    boolean wasSwitched = isSwitched(latency);
                    Object result = chain.proceed();
                    // Only the "no active device" branch skips the cleanup. With a device the
                    // method uses switchLatencyMode(false) and may re-enter the mode right away.
                    if (wasSwitched && chain.getArg(0) == null) finishExit(latency);
                    return result;
                });

        for (Constructor<?> constructor : latencyMode.getDeclaredConstructors()) {
            module.hook(constructor).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                clearStaleProperties();
                return result;
            });
        }
        module.log(Log.INFO, TAG, "Ready; half-done low-latency exits will be completed");
    }

    private boolean isSwitched(Object latency) {
        try {
            return switched.getBoolean(latency);
        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "Could not read the low-latency state", t);
            return false;
        }
    }

    /** Does what switchLatencyMode(false) would have done, if the mode is still off. */
    private void finishExit(Object latency) {
        try {
            synchronized (stateLock.get(latency)) {
                if (switched.getBoolean(latency)) return; // Not exited, or already re-entered.
                setProperty.invoke(null, GAME, "false");
                setProperty.invoke(null, GAME_ULTRA, "false");
                if (powerHandle.getInt(latency) != 0) releasePowerLock.invoke(latency);
            }
            module.log(Log.INFO, TAG, "Completed a low-latency exit: game-mode properties cleared");
        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "Could not complete the low-latency exit", t);
        }
    }

    private void clearStaleProperties() {
        try {
            setProperty.invoke(null, GAME, "false");
            setProperty.invoke(null, GAME_ULTRA, "false");
            module.log(Log.INFO, TAG, "Bluetooth started: game-mode properties cleared");
        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "Could not clear the game-mode properties at start", t);
        }
    }
}
