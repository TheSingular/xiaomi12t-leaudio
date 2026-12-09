package io.github.thesingular.leaudiofix;

import static io.github.thesingular.leaudiofix.ModuleMain.TAG;

import android.util.Log;

import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedInterface.Chain;
import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * Makes the "Low latency mode" switch on a headset's Bluetooth page work while the headset is
 * connected over LE Audio.
 *
 * <p>The switch's change listener in Settings stores the new value only when classic A2DP is
 * connected, or when {@code LocalBluetoothProfileManager.isTbsProfileEnabled()} is true. That
 * check requires {@code ro.boot.hwc} to be "CN", so on other hardware regions a tap in LE Audio
 * mode is dropped without any feedback. The same check guards about fifty other code paths for
 * Xiaomi's own headsets, which is why it is not overridden globally.
 *
 * <p>This hook lets the original listener run first. If the listener dropped the change and the
 * headset is connected over LE Audio, the hook performs the three steps the listener's own
 * branch would have: store the value, update the checkbox, and start the page's timer that
 * re-enables the checkbox.
 */
final class LatencySwitchHook {
    private static final String PAGE = "com.android.settings.bluetooth.DeviceProfilesSettings";
    private static final String DEVICE = "com.android.settingslib.bluetooth.CachedBluetoothDevice";
    private static final String PREFERENCE = "androidx.preference.Preference";
    private static final String CHECK_BOX = "androidx.preference.CheckBoxPreference";

    /** Key of the switch on the page. */
    private static final String SWITCH_KEY = "latency_pre";
    /** Key the Bluetooth app stores the choice under, per headset: 1 on, 0 off, 2 unset. */
    private static final String VALUE_KEY = "latency_val";

    private final XposedModule module;
    private final ClassLoader classLoader;
    private final AtomicBoolean listenerHooked = new AtomicBoolean();

    private Class<?> pageClass;
    private Class<?> preferenceClass;
    private Class<?> checkBoxClass;
    private Field listenerField;
    private Field deviceField;
    private Method reenableLater;
    private Method getKey;
    private Method setChecked;
    private Method getStatus;
    private Method setStatus;
    private Method isLeAudioConnected;

    LatencySwitchHook(XposedModule module, ClassLoader classLoader) {
        this.module = module;
        this.classLoader = classLoader;
    }

    void install() throws ReflectiveOperationException {
        pageClass = classLoader.loadClass(PAGE);
        preferenceClass = classLoader.loadClass(PREFERENCE);
        checkBoxClass = classLoader.loadClass(CHECK_BOX);
        Class<?> deviceClass = classLoader.loadClass(DEVICE);

        listenerField = accessible(pageClass.getDeclaredField("mPrefChangeListener"));
        deviceField = accessible(pageClass.getDeclaredField("mCachedDevice"));
        reenableLater = accessible(
                pageClass.getDeclaredMethod("handleCheckBoxPreferenceEnabled", checkBoxClass));
        getKey = preferenceClass.getMethod("getKey");
        setChecked = checkBoxClass.getMethod("setChecked", boolean.class);
        getStatus = deviceClass.getMethod("getSpecificCodecStatus", String.class);
        setStatus = deviceClass.getMethod("setSpecificCodecStatus", String.class, int.class);
        isLeAudioConnected = deviceClass.getMethod("hasConnectedLeAudioDevice");

        // The listener is an anonymous class whose number can change between Settings builds.
        // Take its class from the page's own field once the first page instance exists.
        for (Constructor<?> constructor : pageClass.getDeclaredConstructors()) {
            module.hook(constructor).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                hookListenerOf(chain.getThisObject());
                return result;
            });
        }
        module.log(Log.INFO, TAG, "Ready; the low-latency switch is hooked when a headset page opens");
    }

    private void hookListenerOf(Object page) {
        if (page == null || listenerHooked.get()) return;
        try {
            Object listener = listenerField.get(page);
            if (listener == null) return;
            Class<?> listenerClass = listener.getClass();
            Method onChange = listenerClass.getDeclaredMethod(
                    "onPreferenceChange", preferenceClass, Object.class);
            Field outer = outerInstanceField(listenerClass);
            if (!listenerHooked.compareAndSet(false, true)) return;

            module.hook(onChange).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                applyIfDropped(chain, outer);
                return result;
            });
            module.log(Log.INFO, TAG, "Low-latency switch hooked in " + listenerClass.getName());
        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "Could not hook the low-latency switch listener", t);
        }
    }

    /** Stores the change if Settings' own listener left the stored value untouched. */
    private void applyIfDropped(Chain chain, Field outer) {
        try {
            Object preference = chain.getArg(0);
            Object newValue = chain.getArg(1);
            if (!checkBoxClass.isInstance(preference) || !(newValue instanceof Boolean)) return;
            if (!SWITCH_KEY.equals(getKey.invoke(preference))) return;

            Object page = outer.get(chain.getThisObject());
            Object device = page == null ? null : deviceField.get(page);
            if (device == null) return;

            boolean enable = (Boolean) newValue;
            int wanted = enable ? 1 : 0;
            int stored = (Integer) getStatus.invoke(device, VALUE_KEY);
            if (stored == wanted) return; // Settings handled it, as it does over classic A2DP.
            if (!(Boolean) isLeAudioConnected.invoke(device)) return;

            setChecked.invoke(preference, enable);
            setStatus.invoke(device, VALUE_KEY, wanted);
            reenableLater.invoke(page, preference);
            module.log(Log.INFO, TAG,
                    "Low latency mode turned " + (enable ? "on" : "off") + " over LE Audio");
        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "Could not apply the low-latency switch", t);
        }
    }

    /** Finds the field through which the anonymous listener reaches the page it belongs to. */
    private Field outerInstanceField(Class<?> listenerClass) throws NoSuchFieldException {
        for (Field field : listenerClass.getDeclaredFields()) {
            if (field.getType() == pageClass) return accessible(field);
        }
        throw new NoSuchFieldException("No reference to " + PAGE + " in " + listenerClass.getName());
    }

    private static <T extends AccessibleObject> T accessible(T member) {
        member.setAccessible(true);
        return member;
    }
}
