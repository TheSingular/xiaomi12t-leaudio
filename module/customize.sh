# Properties-only module. Verify the platform pieces it relies on before installing.

[ "$(getprop ro.product.device)" = "plato" ] ||
  abort "! This module targets the Xiaomi 12T (plato) only."

[ "$(getprop ro.build.version.sdk)" -ge 35 ] ||
  abort "! Android 15 (HyperOS 2) or newer is required."

case "$(getprop persist.vendor.bluetooth.leaudio_mode)" in
  *ums*) ;;
  *) abort "! The vendor image does not declare a MediaTek LE Audio mode (persist.vendor.bluetooth.leaudio_mode)." ;;
esac

[ -f /vendor/lib64/hw/vendor.mediatek.hardware.bluetooth.audio@2.2-impl.so ] ||
  abort "! MediaTek Bluetooth audio HAL 2.2 was not found on the vendor partition."

ui_print "- Platform checks passed"
ui_print "- LE Audio profiles are enabled from the next boot"
ui_print "- New headsets use LE Audio by default only while"
ui_print "  Developer options > Bypass Bluetooth LE Audio Allowlist is on;"
ui_print "  otherwise switch per device in its Bluetooth settings page"
