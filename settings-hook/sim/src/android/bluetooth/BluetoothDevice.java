package android.bluetooth;

public class BluetoothDevice {
    private final String address;

    public BluetoothDevice() {
        this(null);
    }

    public BluetoothDevice(String address) {
        this.address = address;
    }

    public String getAddress() {
        return address;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof BluetoothDevice) || address == null) return false;
        return address.equals(((BluetoothDevice) other).address);
    }

    @Override
    public int hashCode() {
        return address == null ? System.identityHashCode(this) : address.hashCode();
    }
}
