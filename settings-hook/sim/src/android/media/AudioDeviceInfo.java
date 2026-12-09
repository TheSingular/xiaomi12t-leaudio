package android.media;
public class AudioDeviceInfo {
    public static final int TYPE_BUILTIN_MIC = 15;
    public static final int TYPE_BLE_HEADSET = 26;
    private final int type;
    public AudioDeviceInfo(int type) { this.type = type; }
    public int getType() { return type; }
}
