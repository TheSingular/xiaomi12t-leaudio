package com.android.server.audio;

import android.media.AudioDeviceInfo;

public class RecordingActivityMonitor {
    private AudioService mAudioService;
    /** Simulated: the device the next event's recording configuration resolves to. */
    public AudioDeviceInfo device;

    public RecordingActivityMonitor(AudioService audioService) {
        mAudioService = audioService;
    }

    public void onRecordingConfigurationChanged(int event, int riid, int uid, int session,
            int source, int portId, boolean silenced, int[] recordingInfo, Object[] clientEffects,
            Object[] effects, int activeSource, String packName) {
        int rate = recordingInfo.length > 2 ? recordingInfo[2] : 0;
        mAudioService.handleRecordingConfigurationChanged(event, rate, uid, source, device);
    }
}
