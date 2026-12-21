package com.android.bluetooth.le_audio;

import android.bluetooth.BluetoothDevice;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class LeAudioService {
    public static LeAudioService sLeAudioService = new LeAudioService();
    /** Simulated: whether the native LE Audio client instance exists. */
    public static boolean nativeClientExists = true;

    public boolean mLeAudioNativeIsInitialized = true;

    /** Simulated LE Audio state per device: 0 disconnected, 1 connecting, 2 connected. */
    public final Map<BluetoothDevice, Integer> states = new HashMap<>();
    /** Simulated LE Audio connection policy per device: 100 allowed, 0 forbidden, -1 none. */
    public final Map<BluetoothDevice, Integer> policies = new HashMap<>();
    /** Simulated: the members of the coordinated set that the devices belong to. */
    public final List<BluetoothDevice> set = new ArrayList<>();
    /** Simulated native client: the members that have a background connection open. */
    public final Set<BluetoothDevice> background = new HashSet<>();
    /** Every call of setEnabledState, made or refused. */
    public int enableCalls;

    public static synchronized LeAudioService getLeAudioService() {
        return sLeAudioService;
    }

    public int getConnectionState(BluetoothDevice device) {
        return states.getOrDefault(device, 0);
    }

    public int getConnectionPolicy(BluetoothDevice device) {
        return policies.getOrDefault(device, -1);
    }

    /**
     * Model of the stock call that a policy change to "allowed" makes: the native client enables
     * the set and opens a background connection for every member that is disconnected. Before the
     * native client is ready, the stock code logs an error and does nothing.
     */
    public final void setEnabledState(BluetoothDevice device, boolean enabled) {
        enableCalls++;
        if (!mLeAudioNativeIsInitialized) return;
        if (!enabled) {
            background.clear();
            return;
        }
        for (BluetoothDevice member : set) {
            if (getConnectionState(member) == 0) background.add(member);
        }
    }
}
