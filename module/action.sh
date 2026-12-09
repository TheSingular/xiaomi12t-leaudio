#!/system/bin/sh
# Prints the current LE Audio configuration and connection state.

echo "Profile properties:"
for p in bap.unicast.client csip.set_coordinator mcp.server ccp.server vcp.controller hap.client; do
  echo "  bluetooth.profile.$p.enabled = $(getprop bluetooth.profile.$p.enabled)"
done

echo "Master switch (Developer options > Disable Bluetooth LE audio):"
echo "  persist.bluetooth.leaudio_switcher.disabled = $(getprop persist.bluetooth.leaudio_switcher.disabled)"
echo "Allowlist bypass (Developer options):"
echo "  persist.bluetooth.leaudio.bypass_allow_list = $(getprop persist.bluetooth.leaudio.bypass_allow_list)"
echo "MediaTek LE Audio mode:"
echo "  persist.vendor.bluetooth.leaudio_mode = $(getprop persist.vendor.bluetooth.leaudio_mode)"

echo "Bluetooth stack:"
dumpsys bluetooth_manager 2>/dev/null |
  grep -a -E "^  LE_AUDIO$|currentlyActiveGroupId|active configuration name|      state: " |
  sed 's/^ */  /'
