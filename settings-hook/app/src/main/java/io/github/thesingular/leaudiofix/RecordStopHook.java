package io.github.thesingular.leaudiofix;

import static io.github.thesingular.leaudiofix.ModuleMain.TAG;

import android.media.AudioDeviceInfo;
import android.os.Binder;
import android.os.IBinder;
import android.util.Log;

import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * Ends the LE Audio call session that the audio service starts for a recording. Runs in the system
 * server.
 *
 * <p>When an app records from an LE Audio headset, MediaTek's audio service extension starts a
 * "virtual call" so that the headset switches to a two-way configuration. On vendors at API level
 * 33 or lower, {@code AudioDeviceBroker.handleStop} is meant to end that session when the recording
 * stops: it looks up the session's communication route client by the uid of the recording app and
 * hands it to {@code stopBluetoothLeCgForRecord}.
 *
 * <p>The lookup cannot succeed. {@code startBluetoothLeCgForRecord} registers the client through
 * {@code setCommunicationRouteForStartCsClient}, which derives the uid from the pid that delivered
 * the recording event (the system server or the audio server), not from the app. With no client
 * found, {@code handleStop} takes the branch for newer vendors, which does nothing here. The
 * session never ends, the client stays registered, and the headset stays on the call configuration
 * (32 kHz in both directions) for music.
 *
 * <p>This hook remembers the callback and the pid of each session client when it is registered.
 * When {@code handleStop} takes the dead branch, which shows as {@code notifyCgState(false)}, the
 * hook stops those clients through {@code stopBluetoothLeCgForClient}, the routine the stock code
 * was trying to reach, with the pid the client was registered under.
 *
 * <p>Both hooked methods are entered from another jar (services.jar calls into
 * mediatek-services.jar), so inlining by the ahead-of-time compiler cannot bypass them.
 *
 * <p>A second defect sits in front of {@code handleStop}.
 * {@code AudioService.handleRecordingConfigurationChanged} drops every recording event whose
 * recording has no device any more. That is the case for the stop event whenever the app clears
 * its communication device before it stops the recorder, and when the headset has gone away. The
 * app then stays listed as recording over the headset: the session is not ended, and the next
 * recording of that app does not start one, which leaves it without a microphone stream. The hook
 * therefore watches {@code RecordingActivityMonitor.onRecordingConfigurationChanged}, the entry
 * point of the native recording callback, and passes a stop event on to
 * {@code AudioDeviceBroker.handleRecordingConfigurationChanged} when the app is still listed
 * afterwards. The stock stop handling then runs as it does for a stop event with a device.
 */
final class RecordStopHook {
    private static final String EXTENSION_BASE = "com.mediatek.server.audio.AudioServiceExt";
    private static final String EXTENSION = "com.mediatek.server.audio.AudioServiceExtImpl";
    private static final String RECORDING_MONITOR =
            "com.android.server.audio.RecordingActivityMonitor";
    private static final String EVENT_SOURCE = "LeAudioFix: recording ended";
    /** AudioManager.RECORD_CONFIG_EVENT_STOP. */
    private static final int EVENT_STOP = 1;
    /** MediaRecorder.AudioSource.VOICE_COMMUNICATION; the stock code ignores its events. */
    private static final int SOURCE_VOICE_COMMUNICATION = 7;
    /** Positions in the parameter list of onRecordingConfigurationChanged. */
    private static final int ARG_EVENT = 0;
    private static final int ARG_UID = 2;
    private static final int ARG_SOURCE = 4;
    private static final int ARG_RECORDING_INFO = 7;
    /** Position of the client sample rate in the recording info array. */
    private static final int INFO_SAMPLE_RATE = 2;
    /** From this rate on the stock code lists a recorder as "HD". */
    private static final int HD_SAMPLE_RATE = 48000;
    /** More session clients than this cannot be alive; older entries are leftovers. */
    private static final int MAX_CLIENTS = 8;

    private final XposedModule module;
    private final ClassLoader classLoader;
    /** Session clients that were registered and not stopped: callback to registering pid. */
    private final Map<IBinder, Integer> clients = new LinkedHashMap<>();

    private boolean hooked;
    private Field brokerExtension;
    private Field btHelperExtension;
    private Method oldVendor;
    private Method recordingIdle;
    private Method stopForClient;
    private Field monitorService;
    private Field serviceBroker;
    private Field normalRecorders;
    private Field hdRecorders;
    private Method brokerRecordingEvent;

    RecordStopHook(XposedModule module, ClassLoader classLoader) {
        this.module = module;
        this.classLoader = classLoader;
    }

    /**
     * The extension lives in mediatek-services.jar, which the system server loads after start-up
     * with a class loader of its own. Its base class is in services.jar, so the hooks are placed
     * when the first instance is constructed.
     */
    void install() throws ReflectiveOperationException {
        hookRecordingMonitor();
        Class<?> base = classLoader.loadClass(EXTENSION_BASE);
        for (Constructor<?> constructor : base.getDeclaredConstructors()) {
            module.hook(constructor).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object result = chain.proceed();
                onExtensionCreated(chain.getThisObject());
                return result;
            });
        }
    }

    private void hookRecordingMonitor() throws ReflectiveOperationException {
        Class<?> monitor = classLoader.loadClass(RECORDING_MONITOR);
        monitorService = accessible(monitor.getDeclaredField("mAudioService"));
        serviceBroker = accessible(monitorService.getType().getDeclaredField("mDeviceBroker"));
        Class<?> broker = serviceBroker.getType();
        normalRecorders = accessible(broker.getDeclaredField("mSampleRateNormal"));
        hdRecorders = accessible(broker.getDeclaredField("mSampleRateHD"));
        brokerRecordingEvent = accessible(broker.getDeclaredMethod(
                "handleRecordingConfigurationChanged",
                int.class, int.class, int.class, AudioDeviceInfo.class));

        Method callback = null;
        for (Method method : monitor.getDeclaredMethods()) {
            if (method.getName().equals("onRecordingConfigurationChanged")
                    && method.getParameterCount() > ARG_RECORDING_INFO
                    && method.getParameterTypes()[ARG_RECORDING_INFO] == int[].class) {
                callback = method;
            }
        }
        if (callback == null) throw new NoSuchMethodException("onRecordingConfigurationChanged");
        module.hook(callback).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object result = chain.proceed();
            if (Integer.valueOf(EVENT_STOP).equals(chain.getArg(ARG_EVENT))
                    && !Integer.valueOf(SOURCE_VOICE_COMMUNICATION).equals(chain.getArg(ARG_SOURCE))) {
                passOnDroppedStop(chain.getThisObject(), chain.getArg(ARG_UID),
                        chain.getArg(ARG_RECORDING_INFO));
            }
            return result;
        });
    }

    /**
     * Runs after the stock handling of a stop event. If the app is still listed as recording over
     * the headset, the stock code dropped the event, and it is delivered to the broker here.
     */
    private void passOnDroppedStop(Object monitor, Object uid, Object recordingInfo) {
        try {
            if (!(uid instanceof Integer)) return;
            Object broker = serviceBroker.get(monitorService.get(monitor));
            if (broker == null) return;
            boolean hd = ((List<?>) hdRecorders.get(broker)).contains(uid);
            if (!hd && !((List<?>) normalRecorders.get(broker)).contains(uid)) return;
            int[] info = recordingInfo instanceof int[] ? (int[]) recordingInfo : new int[0];
            // The broker picks the list by the rate, so a missing rate must still find the entry.
            int rate = info.length > INFO_SAMPLE_RATE ? info[INFO_SAMPLE_RATE] : 0;
            if (hd != rate >= HD_SAMPLE_RATE) rate = hd ? HD_SAMPLE_RATE : 0;
            module.log(Log.INFO, TAG, "A recording stopped without a device; passing the stop on");
            brokerRecordingEvent.invoke(broker, EVENT_STOP, rate, uid, null);
        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "Could not pass on the stop of a recording", t);
        }
    }

    private synchronized void onExtensionCreated(Object instance) {
        if (hooked || instance == null || !EXTENSION.equals(instance.getClass().getName())) return;
        try {
            hookExtension(instance.getClass());
            hooked = true;
        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "Could not install the recording stop hook", t);
        }
    }

    private void hookExtension(Class<?> extension) throws ReflectiveOperationException {
        brokerExtension = accessible(extension.getDeclaredField("mDeviceBrokerExt"));
        Class<?> broker = brokerExtension.getType();
        btHelperExtension = accessible(broker.getDeclaredField("mBtHelperExt"));
        oldVendor = accessible(
                btHelperExtension.getType().getDeclaredMethod("isVendorBeforeAndroidU"));
        recordingIdle = accessible(broker.getDeclaredMethod("isBleRecordingIdle"));
        stopForClient = accessible(broker.getDeclaredMethod(
                "stopBluetoothLeCgForClient", IBinder.class, int.class, String.class));

        Method start = extension.getMethod(
                "startBluetoothLeCgForRecord", IBinder.class, int.class, int.class);
        module.hook(start).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            // The stock code reads the same value and registers the client under it.
            int pid = Binder.getCallingPid();
            Object result = chain.proceed();
            remember(chain.getArg(0), pid);
            return result;
        });

        Method notifyState = extension.getMethod("notifyCgState", boolean.class);
        module.hook(notifyState).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
            Object result = chain.proceed();
            if (Boolean.FALSE.equals(chain.getArg(0))) stopSessionClients(chain.getThisObject());
            return result;
        });
        module.log(Log.INFO, TAG,
                "Ready; call sessions of finished LE Audio recordings will be ended");
    }

    private static <T extends AccessibleObject> T accessible(T member) {
        member.setAccessible(true);
        return member;
    }

    private void remember(Object callback, int pid) {
        if (!(callback instanceof IBinder)) return;
        synchronized (clients) {
            clients.put((IBinder) callback, pid);
            Iterator<IBinder> oldest = clients.keySet().iterator();
            while (clients.size() > MAX_CLIENTS && oldest.hasNext()) {
                oldest.next();
                oldest.remove();
            }
        }
    }

    /** Does what handleStop meant to do: ends the sessions whose recordings are all over. */
    private void stopSessionClients(Object extension) {
        try {
            Object broker = brokerExtension.get(extension);
            if (broker == null) return;
            if (!Boolean.TRUE.equals(oldVendor.invoke(btHelperExtension.get(broker)))) {
                // On newer vendors the call that just ran is the working path.
                synchronized (clients) {
                    clients.clear();
                }
                return;
            }
            if (!Boolean.TRUE.equals(recordingIdle.invoke(broker))) return;
            Map<IBinder, Integer> pending;
            synchronized (clients) {
                if (clients.isEmpty()) return;
                pending = new LinkedHashMap<>(clients);
                clients.clear();
            }
            // As in the stock stopBluetoothLeCgForRecord.
            long identity = Binder.clearCallingIdentity();
            try {
                for (Map.Entry<IBinder, Integer> client : pending.entrySet()) {
                    Object stopped = stopForClient.invoke(
                            broker, client.getKey(), client.getValue(), EVENT_SOURCE);
                    module.log(Log.INFO, TAG, Boolean.TRUE.equals(stopped)
                            ? "Ended the call session of a finished recording"
                            : "A finished recording had no call session left to end");
                }
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        } catch (Throwable t) {
            module.log(Log.ERROR, TAG, "Could not end the call session of a finished recording", t);
        }
    }
}
