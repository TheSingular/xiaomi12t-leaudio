package com.android.server.audio;

import android.media.AudioDeviceInfo;

/**
 * Model of the one step of the audio service that sits between the recording callback and the
 * device broker, written for this simulation. It is not the firmware's code.
 *
 * <p>Behaviour that is modelled: a recording event whose recording no longer resolves to a
 * device is dropped before the broker sees it (the phone logs "deviceInfo is null"), and events
 * of a voice-communication recorder are ignored.
 */
public class AudioService {
    /** MediaRecorder.AudioSource.VOICE_COMMUNICATION. */
    private static final int SOURCE_VOICE_COMMUNICATION = 7;

    // Read by the hook.
    protected final AudioDeviceBroker mDeviceBroker = new AudioDeviceBroker();

    // Checked by the scenarios.
    public int droppedEvents;

    public AudioDeviceBroker broker() { return mDeviceBroker; }

    void handleRecordingConfigurationChanged(int event, int sampleRate, int uid, int source,
            AudioDeviceInfo deviceInfo) {
        if (deviceInfo == null) {
            droppedEvents++;
            return;
        }
        if (source == SOURCE_VOICE_COMMUNICATION) return;
        mDeviceBroker.handleRecordingConfigurationChanged(event, sampleRate, uid, deviceInfo);
    }
}
