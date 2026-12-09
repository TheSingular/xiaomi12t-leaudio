package com.android.bluetooth.le_audio;

public class LeAudioService {
    public static LeAudioService sLeAudioService = new LeAudioService();
    /** Simulated: whether the native LE Audio client instance exists. */
    public static boolean nativeClientExists = true;

    public boolean mLeAudioNativeIsInitialized = true;

    public static synchronized LeAudioService getLeAudioService() {
        return sLeAudioService;
    }
}
