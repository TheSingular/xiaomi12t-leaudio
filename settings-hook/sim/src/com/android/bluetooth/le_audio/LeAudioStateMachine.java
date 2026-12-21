package com.android.bluetooth.le_audio;

import android.bluetooth.BluetoothDevice;

/**
 * Model of the per-device LE Audio state machine, reduced to what the reconnect hook meets: the
 * device, the service, and the Connecting state's handling of a connection event from the stack.
 */
public class LeAudioStateMachine {
    public final BluetoothDevice mDevice;
    public LeAudioService mService;

    public LeAudioStateMachine(BluetoothDevice device, LeAudioService service) {
        mDevice = device;
        mService = service;
    }

    /** The Connecting state. It leaves for the state that the stack reports. */
    public class Connecting {
        private void processConnectionEvent(int state) {
            // 0: the stack has the device disconnected (a failed attempt, or the 30-second
            // timeout, which the state machine reports to itself as the same event).
            // 2: connected. 3: disconnecting.
            if (state == 0 || state == 2 || state == 3) mService.states.put(mDevice, state);
        }
    }
}
