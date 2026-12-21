package io.github.thesingular.leaudiofix;

import android.util.Log;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam;

/** Entry point, listed in META-INF/xposed/java_init.list. */
public final class ModuleMain extends XposedModule {
    static final String TAG = "LeAudioFix";
    private static final String SETTINGS = "com.android.settings";
    private static final String BLUETOOTH = "com.android.bluetooth";

    private interface Installer {
        void install() throws Throwable;
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!param.isFirstPackage()) return;
        ClassLoader loader = param.getClassLoader();
        switch (param.getPackageName()) {
            case SETTINGS -> install("the latency switch hook",
                    () -> new LatencySwitchHook(this, loader).install());
            case BLUETOOTH -> {
                // Independent fixes: one that fails to install must not take the others with it.
                install("the game-mode exit hook",
                        () -> new GameModeExitHook(this, loader).install());
                install("the call-mode exit hook",
                        () -> new CallModeExitHook(this, loader).install());
                install("the media key players hook",
                        () -> new MediaKeyPlayersHook(this, loader).install());
                install("the reconnect hook",
                        () -> new LeAudioReconnectHook(this, loader).install());
            }
            default -> { }
        }
    }

    @Override
    public void onSystemServerStarting(SystemServerStartingParam param) {
        ClassLoader loader = param.getClassLoader();
        install("the recording stop hook", () -> new RecordStopHook(this, loader).install());
    }

    private void install(String what, Installer installer) {
        try {
            installer.install();
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "Could not install " + what, t);
        }
    }
}
