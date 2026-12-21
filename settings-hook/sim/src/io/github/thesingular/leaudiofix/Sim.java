package io.github.thesingular.leaudiofix;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.media.AudioDeviceInfo;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;

import com.android.bluetooth.btservice.AdapterService;
import com.android.bluetooth.le_audio.LeAudioService;
import com.android.bluetooth.le_audio.LeAudioStateMachine;
import com.android.bluetooth.mcp.MediaControlProfile;
import com.android.bluetooth.tbs.TbsGeneric;
import com.android.bluetooth.tbs.TbsService;
import com.android.server.audio.AudioDeviceBroker;
import com.android.server.audio.AudioService;
import com.android.server.audio.RecordingActivityMonitor;
import com.mediatek.server.audio.AudioDeviceBrokerExt;
import com.mediatek.server.audio.AudioServiceExt;
import com.mediatek.server.audio.AudioServiceExtImpl;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedInterface.Chain;
import io.github.libxposed.api.XposedInterface.HookBuilder;
import io.github.libxposed.api.XposedInterface.Hooker;
import io.github.libxposed.api.XposedModule;

/**
 * Off-device simulation of the two call-mode hooks, the media key hook and the reconnect hook. The
 * stock classes are small models of the behaviour the hooks meet on the phone, not the firmware's
 * code; the Xposed framework is a registry that routes calls through the hookers. Calls that a
 * stock method makes to itself are not routed, which matches the worst case on the phone (callees
 * compiled into their callers).
 */
public final class Sim {
    static final class Module extends XposedModule { }

    static final Map<Executable, Hooker> HOOKS = new HashMap<>();
    static final List<String> LOG = new ArrayList<>();
    static int errors;
    static int failures;
    static int checks;

    static Module newModule() {
        HOOKS.clear();
        LOG.clear();
        errors = 0;
        Module module = new Module();
        ClassLoader loader = Sim.class.getClassLoader();
        XposedInterface framework = (XposedInterface) Proxy.newProxyInstance(loader,
                new Class<?>[] {XposedInterface.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "hook": return builder((Executable) args[0]);
                        case "log":
                            if ((int) args[0] >= 6) errors++;
                            LOG.add((String) args[2]);
                            return null;
                        default: return defaultValue(method.getReturnType());
                    }
                });
        module.attachFramework(framework, () -> { });
        return module;
    }

    static HookBuilder builder(Executable target) {
        return (HookBuilder) Proxy.newProxyInstance(Sim.class.getClassLoader(),
                new Class<?>[] {HookBuilder.class}, (proxy, method, args) -> {
                    if (method.getName().equals("intercept")) {
                        HOOKS.put(target, (Hooker) args[0]);
                        return null;
                    }
                    return proxy;
                });
    }

    static Object defaultValue(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        return null;
    }

    /** Calls a method the way another class would: through its hooker when it has one. */
    static Object call(Object target, String name, Object... args) throws Throwable {
        Method method = null;
        for (Class<?> c = target.getClass(); c != null && method == null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == args.length) method = m;
            }
        }
        if (method == null) throw new NoSuchMethodException(name);
        method.setAccessible(true);
        return through(method, target, args, HOOKS.get(method));
    }

    /** Runs the hookers of the constructors of {@code base}, as constructing {@code instance} does. */
    static void constructed(Class<?> base, Object instance) throws Throwable {
        for (Constructor<?> constructor : base.getDeclaredConstructors()) {
            Hooker hooker = HOOKS.get(constructor);
            if (hooker != null) through(constructor, instance, new Object[0], hooker);
        }
    }

    static Object through(Executable target, Object self, Object[] args, Hooker hooker)
            throws Throwable {
        if (hooker == null) return invoke(target, self, args);
        Chain chain = (Chain) Proxy.newProxyInstance(Sim.class.getClassLoader(),
                new Class<?>[] {Chain.class}, (proxy, method, a) -> {
                    switch (method.getName()) {
                        case "getThisObject": return self;
                        case "getArg": return args[(int) a[0]];
                        case "getArgs": return Arrays.asList(args);
                        case "getExecutable": return target;
                        case "proceed": return invoke(target, self, args);
                        default: throw new UnsupportedOperationException(method.getName());
                    }
                });
        return hooker.intercept(chain);
    }

    static Object invoke(Executable target, Object self, Object[] args) throws Throwable {
        if (!(target instanceof Method)) return null; // A constructor: the instance exists already.
        try {
            return ((Method) target).invoke(self, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    static void expect(boolean condition, String what) {
        checks++;
        if (!condition) {
            failures++;
            System.out.println("    FAIL: " + what);
        }
    }

    static boolean logged(String part) {
        return logCount(part) > 0;
    }

    static int logCount(String part) {
        int count = 0;
        for (String line : LOG) if (line.contains(part)) count++;
        return count;
    }

    static void settle() {
        Handler.advance(600);
    }

    // ---- Bluetooth side -------------------------------------------------------------------

    static TbsService tbs;
    static TbsService.ActiveDeviceChangedReceiver receiver;

    static void bluetooth(String title) throws Throwable {
        System.out.println("BT  " + title);
        Handler.reset();
        TbsService.nativeInCall = false;
        TbsService.nativeInRecord = false;
        TbsService.nativeStops = 0;
        TbsService.nativeAborts = 0;
        TbsGeneric.handovers = 0;
        LeAudioService.nativeClientExists = true;
        LeAudioService.sLeAudioService = new LeAudioService();
        AdapterService.sAdapterService = new AdapterService();
        tbs = new TbsService();
        receiver = tbs.new ActiveDeviceChangedReceiver();
        new CallModeExitHook(newModule(), Sim.class.getClassLoader()).install();
        expect(errors == 0 && logged("Ready"), "hook installs cleanly");
    }

    static void headsetGone() throws Throwable {
        tbs.audioOn = false;
        call(receiver, "onReceive", null, new Intent(null));
    }

    static void calls(int active) throws Throwable {
        call(tbs, "phoneStateChanged", active, 0, 0, "", 0, "");
    }

    static void bluetoothScenarios() throws Throwable {
        bluetooth("clean virtual call: the stock code stops it, the hook stays out");
        call(tbs, "startIsoUsingVirtualVoiceCall", 0);
        expect(TbsService.nativeInCall, "native call started");
        expect(Boolean.TRUE.equals(call(tbs, "stopIsoUsingVirtualVoiceCall", 0)), "stock stop ran");
        settle();
        expect(!TbsService.nativeInCall && TbsService.nativeStops == 1, "exactly one native stop");
        expect(TbsGeneric.handovers == 1 && !logged("Completed"), "hook did not act");

        bluetooth("stop skipped while a call is listed, finished when the list is empty");
        call(tbs, "startIsoUsingVirtualVoiceCall", 0);
        calls(1);
        expect(Boolean.FALSE.equals(call(tbs, "stopIsoUsingVirtualVoiceCall", 0)), "stock stop bailed");
        settle();
        expect(TbsService.nativeInCall && TbsService.nativeStops == 0, "left alone while listed");
        expect(logged("skipped a virtual-call stop"), "skip is logged");
        calls(0);
        expect(TbsService.nativeInCall, "not stopped before the settle time");
        settle();
        expect(!TbsService.nativeInCall && TbsService.nativeStops == 1, "hook stopped it once");
        expect(TbsGeneric.handovers == 1 && logged("Completed"), "handover and log");
        calls(0);
        settle();
        expect(TbsService.nativeStops == 1, "no second stop");

        bluetooth("headset goes away during a virtual call");
        call(tbs, "startIsoUsingVirtualVoiceCall", 0);
        headsetGone();
        expect(TbsService.nativeInCall && !tbs.mVirtualCallStarted, "stock left the flag set");
        settle();
        expect(!TbsService.nativeInCall && TbsService.nativeStops == 1, "hook stopped it");

        bluetooth("headset goes away because Bluetooth is turning off");
        call(tbs, "startIsoUsingVirtualVoiceCall", 0);
        AdapterService.sAdapterService.state = 13;
        headsetGone();
        settle();
        expect(TbsService.nativeStops == 0 && TbsService.nativeAborts == 0, "no native call");
        call(tbs, "stop");
        AdapterService.sAdapterService.state = 12;
        calls(0);
        settle();
        expect(TbsService.nativeStops == 0, "state forgotten with the service");

        bluetooth("headset goes away and the native LE Audio client is gone");
        call(tbs, "startIsoUsingVirtualVoiceCall", 0);
        LeAudioService.nativeClientExists = false;
        LeAudioService.sLeAudioService.mLeAudioNativeIsInitialized = false;
        headsetGone();
        settle();
        expect(TbsService.nativeStops == 0 && TbsService.nativeAborts == 0, "no native call");
        LeAudioService.sLeAudioService = null;
        calls(0);
        settle();
        expect(TbsService.nativeStops == 0 && errors == 0, "no service, no call, no error");

        bluetooth("fresh process: events without any call");
        headsetGone();
        calls(0);
        call(tbs, "disconnectAudio");
        settle();
        expect(TbsService.nativeStops == 0 && Handler.pending() == 0, "nothing happens");

        bluetooth("modem call, clean end");
        call(tbs, "connectAudio");
        calls(1);
        calls(0);
        tbs.callRemoved();
        settle();
        expect(TbsService.nativeInCall && TbsService.nativeStops == 0, "kept while the call owns it");
        tbs.audioOn = true;
        call(tbs, "disconnectAudio");
        settle();
        expect(!TbsService.nativeInCall && TbsService.nativeStops == 1, "one stock stop");

        bluetooth("modem call, stock disconnect skips the stop");
        call(tbs, "connectAudio");
        calls(1);
        calls(0);
        tbs.callRemoved();
        tbs.audioOn = false;
        expect(Boolean.TRUE.equals(call(tbs, "disconnectAudio")), "stock returned early");
        expect(TbsService.nativeInCall, "flag left set");
        settle();
        expect(!TbsService.nativeInCall && TbsService.nativeStops == 1, "hook stopped it");

        bluetooth("a new call starts before the check runs");
        call(tbs, "startIsoUsingVirtualVoiceCall", 0);
        headsetGone();
        call(tbs, "startIsoUsingVirtualVoiceCall", 0);
        settle();
        expect(TbsService.nativeInCall && TbsService.nativeStops == 0, "new call untouched");
        call(tbs, "stopIsoUsingVirtualVoiceCall", 0);
        settle();
        expect(!TbsService.nativeInCall && TbsService.nativeStops == 1, "one stock stop");

        bluetooth("recording-state session ended with a plain stop");
        call(tbs, "startIsoUsingVirtualVoiceCall", 128);
        expect(TbsService.nativeInRecord && !TbsService.nativeInCall, "record flag set");
        call(tbs, "stopIsoUsingVirtualVoiceCall", 0);
        expect(TbsService.nativeInRecord, "stock stop missed the record flag");
        settle();
        expect(!TbsService.nativeInRecord && TbsService.nativeStops == 2, "hook cleared it");

        bluetooth("recording-state session ended with its own state");
        call(tbs, "startIsoUsingVirtualVoiceCall", 128);
        call(tbs, "stopIsoUsingVirtualVoiceCall", 128);
        settle();
        expect(!TbsService.nativeInRecord && TbsService.nativeStops == 1, "hook stays out");

        bluetooth("headset goes away during a recording-state session");
        call(tbs, "startIsoUsingVirtualVoiceCall", 128);
        headsetGone();
        settle();
        expect(!TbsService.nativeInRecord && !TbsService.nativeInCall, "both flags clear");
        expect(TbsService.nativeStops == 2, "one stop per flag");

        bluetooth("voice recognition, clean");
        call(tbs, "startVoiceRecognition", (Object) null);
        call(tbs, "stopVoiceRecognition", (Object) null);
        settle();
        expect(!TbsService.nativeInCall && TbsService.nativeStops == 1, "hook stays out");

        bluetooth("newer vendor: the hook does nothing");
        tbs.firstApiLevel = 34;
        call(tbs, "startIsoUsingVirtualVoiceCall", 0);
        calls(1);
        call(tbs, "stopIsoUsingVirtualVoiceCall", 0);
        calls(0);
        settle();
        expect(TbsService.nativeInCall && TbsService.nativeStops == 0, "left to the stock path");
    }

    // ---- Bluetooth side: media buttons --------------------------------------------------------

    static final String ADDED_PLAYER = MediaKeyPlayersHook.KEY_EVENT_PLAYERS[0];

    static void media(String title, boolean withHook) throws Throwable {
        System.out.println("BT  " + title);
        Module module = newModule();
        if (withHook) {
            new MediaKeyPlayersHook(module, Sim.class.getClassLoader()).install();
            expect(errors == 0 && logged("Ready"), "hook installs cleanly");
        }
    }

    /** Creates the stock object the way the Bluetooth app does: its constructor is hooked. */
    static MediaControlProfile newMediaControl() throws Throwable {
        MediaControlProfile mediaControl = new MediaControlProfile();
        constructed(MediaControlProfile.class, mediaControl);
        return mediaControl;
    }

    static int nextTrack(MediaControlProfile mediaControl, String player) {
        mediaControl.activePlayer = player;
        int before = mediaControl.keyEvents;
        mediaControl.nextTrack();
        return mediaControl.keyEvents - before;
    }

    static void mediaScenarios() throws Throwable {
        int extra = MediaKeyPlayersHook.KEY_EVENT_PLAYERS.length;

        media("media buttons: an added player gets key events, others keep the skip control", true);
        MediaControlProfile mediaControl = newMediaControl();
        expect(mediaControl.needAvrcpControlPackages.length == 1 + extra, "players added");
        expect(mediaControl.needAvrcpControlPackages[0].equals(MediaControlProfile.STOCK_PLAYER),
                "stock entry kept");
        expect(logCount("Key events over LE Audio for") == 1 && errors == 0, "logged once");
        expect(nextTrack(mediaControl, ADDED_PLAYER) == 1, "key event for the added player");
        expect(nextTrack(mediaControl, ADDED_PLAYER.toUpperCase()) == 1, "whatever its case");
        expect(nextTrack(mediaControl, MediaControlProfile.STOCK_PLAYER) == 1,
                "key event for the stock player");
        expect(nextTrack(mediaControl, "com.example.music") == 0
                && mediaControl.transportControls == 1, "skip control for any other player");

        media("media buttons: control run without the hook reproduces the report", false);
        mediaControl = newMediaControl();
        expect(mediaControl.needAvrcpControlPackages.length == 1, "stock list untouched");
        expect(nextTrack(mediaControl, ADDED_PLAYER) == 0 && mediaControl.transportControls == 1,
                "the player gets a skip, not a key event");

        media("media buttons: the hook meets one object twice, then a second object", true);
        mediaControl = new MediaControlProfile();
        constructed(MediaControlProfile.class, mediaControl);
        constructed(MediaControlProfile.class, mediaControl);
        expect(mediaControl.needAvrcpControlPackages.length == 1 + extra, "no duplicates");
        expect(logCount("Key events over LE Audio for") == 1, "second pass is silent");
        MediaControlProfile second = newMediaControl();
        expect(second.needAvrcpControlPackages.length == 1 + extra
                && logCount("Key events over LE Audio for") == 2 && errors == 0,
                "a new object gets the players as well");

        media("media buttons: a stock list that already names the player", true);
        mediaControl = new MediaControlProfile();
        mediaControl.needAvrcpControlPackages = new String[] {
                MediaControlProfile.STOCK_PLAYER, ADDED_PLAYER.toUpperCase()};
        constructed(MediaControlProfile.class, mediaControl);
        int named = 0;
        for (String player : mediaControl.needAvrcpControlPackages) {
            if (player.equalsIgnoreCase(ADDED_PLAYER)) named++;
        }
        expect(named == 1, "not added a second time");
        expect(nextTrack(mediaControl, ADDED_PLAYER) == 1 && errors == 0, "still a key event");
    }

    // ---- System server side ----------------------------------------------------------------

    static AudioServiceExtImpl extension;
    static AudioDeviceBrokerExt broker;

    static void systemServer(String title) throws Throwable {
        System.out.println("SYS " + title);
        Binder.callingPid = 2166;
        Binder.identityCleared = 0;
        new RecordStopHook(newModule(), Sim.class.getClassLoader()).install();
        expect(errors == 0 && HOOKS.size() == 2, "hooks the recording callback, waits for the extension");
        constructed(AudioServiceExt.class, new AudioServiceExt());
        expect(HOOKS.size() == 2, "ignores the base class");
        extension = new AudioServiceExtImpl();
        broker = extension.broker();
        constructed(AudioServiceExt.class, extension);
        expect(errors == 0 && HOOKS.size() == 4 && logged("Ready"), "hooks the implementation");
    }

    static void systemScenarios() throws Throwable {
        systemServer("recording ends: the session is ended with the registered pid");
        Binder app = new Binder();
        call(extension, "startBluetoothLeCgForRecord", app, 12216, 16000);
        expect(broker.sessionOn && broker.clients.size() == 1, "session registered");
        call(extension, "notifyCgState", true);
        expect(broker.stopCalls == 0, "state 'on' is ignored");
        call(extension, "notifyCgState", false);
        expect(broker.stopCalls == 1 && !broker.sessionOn && broker.clients.isEmpty(), "ended");
        expect(Binder.identityCleared == 0 && logged("Ended the call session"), "identity, log");
        call(extension, "notifyCgState", false);
        expect(broker.stopCalls == 1, "nothing left to end");

        systemServer("another app still records");
        call(extension, "startBluetoothLeCgForRecord", new Binder(), 12216, 16000);
        broker.recordingIdle = false;
        call(extension, "notifyCgState", false);
        expect(broker.stopCalls == 0 && broker.sessionOn, "kept");
        broker.recordingIdle = true;
        call(extension, "notifyCgState", false);
        expect(broker.stopCalls == 1 && !broker.sessionOn, "ended once idle");

        systemServer("two sessions registered from the same process");
        call(extension, "startBluetoothLeCgForRecord", new Binder(), 12216, 16000);
        call(extension, "startBluetoothLeCgForRecord", new Binder(), 12300, 48000);
        expect(broker.clients.size() == 1, "the stock code keeps one client per pid");
        call(extension, "notifyCgState", false);
        expect(broker.stopCalls == 2 && !broker.sessionOn && broker.clients.isEmpty(), "ended");
        expect(logged("Ended the call session") && logged("no call session left"), "both logged");

        systemServer("newer vendor: nothing to add");
        broker.setOldVendor(false);
        call(extension, "startBluetoothLeCgForRecord", new Binder(), 12216, 16000);
        call(extension, "notifyCgState", false);
        expect(broker.stopCalls == 0, "no stop");
        broker.setOldVendor(true);
        call(extension, "notifyCgState", false);
        expect(broker.stopCalls == 0, "and nothing remembered");

        systemServer("the stock stop routine throws");
        call(extension, "startBluetoothLeCgForRecord", new Binder(), 12216, 16000);
        broker.failStop = true;
        call(extension, "notifyCgState", false);
        expect(errors == 1 && Binder.identityCleared == 0, "contained, identity restored");
        broker.failStop = false;
        call(extension, "notifyCgState", false);
        expect(errors == 1, "no further error");

        systemServer("a start without a callback");
        call(extension, "startBluetoothLeCgForRecord", null, 12216, 16000);
        call(extension, "notifyCgState", false);
        expect(broker.stopCalls == 0 && errors == 0, "ignored");
    }

    // ---- System server side, with the stock recording bookkeeping in front -------------------

    static final int APP = 12216;
    static final int OTHER_APP = 12300;
    static final AudioDeviceInfo BUDS = new AudioDeviceInfo(AudioDeviceInfo.TYPE_BLE_HEADSET);
    static final AudioDeviceInfo PHONE_MIC = new AudioDeviceInfo(AudioDeviceInfo.TYPE_BUILTIN_MIC);

    static AudioService audio;
    static AudioDeviceBroker stock;
    static RecordingActivityMonitor monitor;

    static void pipeline(String title) throws Throwable {
        systemServer(title);
        audio = new AudioService();
        stock = audio.broker();
        monitor = new RecordingActivityMonitor(audio);
        stock.extension = new AudioDeviceBroker.Extension() {
            @Override public void startBluetoothLeCgForRecord(IBinder cb, int uid, int rate)
                    throws Throwable {
                call(extension, "startBluetoothLeCgForRecord", cb, uid, rate);
            }

            @Override public void notifyCgState(boolean on) throws Throwable {
                call(extension, "notifyCgState", on);
            }
        };
        broker.idle = stock::idle;
    }

    static Object[] event(int event, int uid, int source, int[] info) {
        return new Object[] {event, 1, uid, 1, source, 0, false, info, null, null, source, "app"};
    }

    /** A recording event that arrives through the native callback, with the given device. */
    static void recording(int event, int uid, int source, int rate, AudioDeviceInfo device)
            throws Throwable {
        monitor.device = device;
        call(monitor, "onRecordingConfigurationChanged",
                event(event, uid, source, new int[] {0, 0, rate, 0, 0, rate}));
    }

    static void pipelineScenarios() throws Throwable {
        pipeline("stop event with a device: the stock path reaches the hook, nothing is passed on");
        recording(2, APP, 6, 16000, BUDS);
        expect(broker.sessionOn && stock.normal().contains(APP), "session started and listed");
        recording(1, APP, 6, 16000, BUDS);
        expect(stock.normal().isEmpty() && stock.deadBranches == 1, "stock stop ran");
        expect(broker.stopCalls == 1 && !broker.sessionOn, "session ended once");
        expect(!logged("passing the stop on"), "no second delivery");

        pipeline("stop event without a device: passed on, session ended, next session starts");
        recording(2, APP, 6, 16000, BUDS);
        recording(1, APP, 6, 16000, null);
        expect(audio.droppedEvents == 1 && logged("passing the stop on"), "dropped, then passed on");
        expect(stock.normal().isEmpty() && broker.stopCalls == 1 && !broker.sessionOn, "ended");
        recording(2, APP, 6, 16000, BUDS);
        expect(broker.sessionOn && broker.clients.size() == 1, "the next recording gets a session");
        recording(1, APP, 6, 16000, BUDS);
        expect(!broker.sessionOn && errors == 0, "and it ends as well");

        pipeline("control: the same events without the callback hook reproduce the bug");
        recording(2, APP, 6, 16000, BUDS);
        monitor.device = null;
        monitor.onRecordingConfigurationChanged(1, 1, APP, 1, 6, 0, false,
                new int[] {0, 0, 16000}, null, null, 6, "app");
        expect(stock.normal().contains(APP) && broker.sessionOn && broker.stopCalls == 0,
                "stale entry, session never ended");
        broker.sessionOn = false; // as if the headset had gone away
        monitor.device = BUDS;
        monitor.onRecordingConfigurationChanged(2, 1, APP, 1, 6, 0, false,
                new int[] {0, 0, 16000}, null, null, 6, "app");
        expect(!broker.sessionOn, "the next recording gets no session");

        pipeline("stop of a voice-communication recorder is left to the stock code");
        recording(2, APP, 6, 16000, BUDS);
        recording(1, APP, 7, 16000, null);
        expect(stock.normal().contains(APP) && broker.stopCalls == 0, "not passed on");

        pipeline("48 kHz recorder whose stop event carries another rate");
        recording(2, APP, 6, 48000, BUDS);
        expect(stock.hd().contains(APP), "listed as HD");
        recording(1, APP, 6, 16000, null);
        expect(stock.hd().isEmpty() && broker.stopCalls >= 1 && !broker.sessionOn, "found and ended");

        pipeline("stop without a device while another app still records");
        recording(2, APP, 6, 16000, BUDS);
        recording(2, OTHER_APP, 6, 16000, BUDS);
        recording(1, APP, 6, 16000, null);
        expect(!stock.normal().contains(APP) && stock.keptForOthers == 1, "entry removed");
        expect(broker.stopCalls == 0 && broker.sessionOn, "session kept for the other app");
        recording(1, OTHER_APP, 6, 16000, BUDS);
        expect(stock.idle() && !broker.sessionOn, "ended with the last recorder");

        pipeline("stop without a device while an app holds a call mode");
        recording(2, APP, 6, 16000, BUDS);
        stock.inCommunication = true;
        recording(1, APP, 6, 16000, null);
        expect(stock.normal().isEmpty() && broker.stopCalls == 0 && broker.sessionOn,
                "entry removed, session left to the call as the stock code does");

        pipeline("stop without a device and without recording info");
        recording(2, APP, 6, 16000, BUDS);
        monitor.device = null;
        call(monitor, "onRecordingConfigurationChanged", event(1, APP, 6, new int[0]));
        expect(stock.normal().isEmpty() && !broker.sessionOn && errors == 0, "ended");

        pipeline("the broker throws while the stop is passed on");
        recording(2, APP, 6, 16000, BUDS);
        stock.failRecordingEvent = true;
        recording(1, APP, 6, 16000, null);
        expect(errors == 1 && broker.sessionOn, "contained");
        stock.failRecordingEvent = false;
        recording(1, APP, 6, 16000, null);
        expect(errors == 1 && !broker.sessionOn, "works on the next stop");

        pipeline("recording moves to the phone microphone, then stops");
        recording(2, APP, 6, 16000, BUDS);
        recording(2, APP, 6, 16000, PHONE_MIC);
        expect(stock.normal().isEmpty() && !broker.sessionOn, "ended by the stock update path");
        recording(1, APP, 6, 16000, PHONE_MIC);
        expect(broker.stopCalls == 1 && !logged("passing the stop on"), "nothing more to do");
    }

    // ---- Background reconnection -----------------------------------------------------------

    static final BluetoothDevice FIRST = new BluetoothDevice("00:11:22:33:44:01");
    static final BluetoothDevice SECOND = new BluetoothDevice("00:11:22:33:44:02");
    static LeAudioService leAudio;

    /** Two earbuds of one set, both connecting with LE Audio allowed, as at a Bluetooth start. */
    static void reconnect(String title, boolean withHook) throws Throwable {
        System.out.println("RC  " + title);
        Handler.reset();
        AdapterService.sAdapterService = new AdapterService();
        leAudio = new LeAudioService();
        leAudio.set.add(FIRST);
        leAudio.set.add(SECOND);
        for (BluetoothDevice earbud : leAudio.set) {
            leAudio.states.put(earbud, 1);
            leAudio.policies.put(earbud, 100);
        }
        Module module = newModule();
        if (withHook) {
            new LeAudioReconnectHook(module, Sim.class.getClassLoader()).install();
            expect(errors == 0 && logged("Ready"), "hook installs cleanly");
        }
    }

    /** The stack reports a connection event for an earbud whose state machine is connecting. */
    static void stackEvent(BluetoothDevice earbud, int state) throws Throwable {
        LeAudioStateMachine machine = new LeAudioStateMachine(earbud, leAudio);
        call(machine.new Connecting(), "processConnectionEvent", state);
    }

    static void waitOut() {
        Handler.advance(LeAudioReconnectHook.SETTLE_MS + 100);
    }

    static void reconnectScenarios() throws Throwable {
        reconnect("reconnect: failed attempts at a Bluetooth start arm background reconnection",
                true);
        stackEvent(FIRST, 0);
        stackEvent(SECOND, 0);
        expect(leAudio.enableCalls == 0, "nothing before the stack has settled");
        waitOut();
        expect(leAudio.background.contains(FIRST) && leAudio.background.contains(SECOND),
                "both earbuds wait in the background");
        expect(logCount("background reconnection armed") == 2 && errors == 0,
                "logged once per earbud");

        reconnect("reconnect: control run without the hook reproduces the report", false);
        stackEvent(FIRST, 0);
        stackEvent(SECOND, 0);
        waitOut();
        expect(leAudio.enableCalls == 0 && leAudio.background.isEmpty(),
                "both earbuds are left disconnected");

        reconnect("reconnect: the earbud connects before the stack has settled", true);
        stackEvent(FIRST, 0);
        leAudio.states.put(FIRST, 2);
        waitOut();
        expect(leAudio.enableCalls == 0 && !logged("armed"), "no call for a connected earbud");

        reconnect("reconnect: LE Audio switched off or no policy: left alone", true);
        leAudio.policies.put(FIRST, 0);
        stackEvent(FIRST, 0);
        waitOut();
        expect(leAudio.enableCalls == 0, "no call when the policy forbids LE Audio");
        leAudio.policies.put(FIRST, -1);
        stackEvent(FIRST, 0);
        waitOut();
        expect(leAudio.enableCalls == 0 && errors == 0, "nor for a device without a policy");

        reconnect("reconnect: Bluetooth going off, native client not ready: left alone", true);
        AdapterService.sAdapterService.state = BluetoothAdapter.STATE_TURNING_OFF;
        stackEvent(FIRST, 0);
        waitOut();
        expect(leAudio.enableCalls == 0, "no call while the adapter turns off");
        AdapterService.sAdapterService.state = BluetoothAdapter.STATE_ON;
        leAudio.mLeAudioNativeIsInitialized = false;
        stackEvent(FIRST, 0);
        waitOut();
        expect(leAudio.enableCalls == 0 && errors == 0,
                "no call before the native client is ready");

        reconnect("reconnect: a successful connection needs nothing", true);
        stackEvent(FIRST, 2);
        expect(Handler.pending() == 0, "nothing scheduled");
        waitOut();
        expect(leAudio.enableCalls == 0, "no call");

        reconnect("reconnect: repeated failures of one earbud make one call", true);
        stackEvent(FIRST, 0);
        Handler.advance(LeAudioReconnectHook.SETTLE_MS / 2);
        stackEvent(FIRST, 0);
        waitOut();
        expect(leAudio.enableCalls == 1 && logCount("armed") == 1,
                "the second failure replaces the first");
    }

    public static void main(String[] args) throws Throwable {
        bluetoothScenarios();
        mediaScenarios();
        reconnectScenarios();
        systemScenarios();
        pipelineScenarios();
        System.out.println(failures == 0
                ? "ALL PASSED (" + checks + " checks)"
                : failures + " of " + checks + " checks FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }
}
