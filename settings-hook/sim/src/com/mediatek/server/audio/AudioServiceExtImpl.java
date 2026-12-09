package com.mediatek.server.audio;
import android.os.Binder;
import android.os.IBinder;
public class AudioServiceExtImpl extends AudioServiceExt {
    private AudioDeviceBrokerExt mDeviceBrokerExt = new AudioDeviceBrokerExt();
    public AudioDeviceBrokerExt broker() { return mDeviceBrokerExt; }
    @Override public void startBluetoothLeCgForRecord(IBinder cb, int uid, int sampleRate) {
        if (cb == null || mDeviceBrokerExt == null) return;
        mDeviceBrokerExt.register(cb, Binder.getCallingPid()); // The app uid is ignored, as in the stock code.
    }
    @Override public void notifyCgState(boolean state) { }
}
