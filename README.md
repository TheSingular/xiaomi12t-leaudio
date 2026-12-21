# LE Audio on the Xiaomi 12T

Bluetooth LE Audio for the Xiaomi 12T (`plato`), which Xiaomi ships with the feature switched
off. There are two parts:

- **`module/`** is a KernelSU module that sets eight system properties. That is all it takes
  to switch LE Audio on, because the controller, the Bluetooth stack and the audio HAL of this
  phone already support it.
- **`settings-hook/`** is an LSPosed module with six hooks. Five repair defects in the
  firmware's LE Audio code that only show once the feature is on: a low-latency switch that
  ignores taps, a game-mode property that is never cleared, two ways in which the headset
  stays in call mode and plays music at call quality, and earbuds that the phone stops trying
  to reconnect after a failed attempt. The sixth makes the headset's previous and next buttons
  work in Audible as they do over classic Bluetooth.

The two parts are independent. The KernelSU module alone gives you LE Audio; the hooks make it
behave.

Unofficial. Not affiliated with or endorsed by Xiaomi, MediaTek or JBL.

## Tested on

| Part | Tested with |
| --- | --- |
| Phone | Xiaomi 12T, `plato` (global), MediaTek Dimensity 8100-Ultra (MT6895) |
| Firmware | HyperOS OS2.0.217.0.VLQMIXM: an Android 15 system on an Android 12 vendor image (`ro.board.first_api_level=31`). On OS2.0.219.0.VLQMIXM the properties apply and the hooks install without errors (checked 2026-12-09). Of the fixes, `MediaKeyPlayersHook` and `LeAudioReconnectHook` have been exercised on that build; the other four were verified on 217. |
| Root | KernelSU Next, and Vector 2.2 as the Xposed framework (libxposed API 102) |
| Headset | JBL Tour Pro 3 with its LE Audio mode switched on |

One phone, one firmware build, one headset. Read [Known issues](#known-issues) and
[Limits](#limits) before you rely on it.

## What was switched off, and why properties are enough

Xiaomi's `/product/etc/build.prop` sets the six LE Audio profile properties to `false`.
Everything underneath is present:

| Layer | What the phone has |
| --- | --- |
| Controller | MediaTek, HCI version 13 (Bluetooth 5.4). Its LE feature list includes CIS Central, CIS Peripheral, ISO Broadcaster and Synchronized Receiver, with the commands for connected and broadcast isochronous groups. |
| Bluetooth stack | The `com.android.btservices` APEX is MediaTek's and Xiaomi's build of the Android 15 stack. It has code paths of its own for vendor images at API level 33 or lower, and a HIDL client for MediaTek's audio HAL. |
| Bluetooth audio HAL | HIDL `android.hardware.bluetooth.audio@2.1` and `vendor.mediatek.hardware.bluetooth.audio@2.2`; the second one has an LE Audio offload provider. |
| Primary audio HAL | Handles the BLE headset device through the audio DSP, with PCM devices for playback and capture over LE Audio. |
| Audio policy | `/vendor/build.prop` sets `persist.vendor.bluetooth.leaudio_mode=ums-cg`, so the policy manager already loads a configuration that declares the BLE ports. |

On this vendor level the stack decides on hardware offload from
`persist.vendor.bluetooth.leaudio_mode`, not from AOSP's
`ro.bluetooth.leaudio_offload.supported` and `persist.bluetooth.leaudio_offload.disabled`.
The module leaves all three as shipped.

### What the module sets

```
bluetooth.profile.bap.unicast.client.enabled=true
bluetooth.profile.csip.set_coordinator.enabled=true
bluetooth.profile.mcp.server.enabled=true
bluetooth.profile.ccp.server.enabled=true
bluetooth.profile.vcp.controller.enabled=true
bluetooth.profile.hap.client.enabled=true
ro.bluetooth.leaudio_switcher.supported=true
log.tag.CheckLeaudioSupport=VERBOSE
```

- The six `bluetooth.profile.*` properties start the LE Audio services: the unicast client
  and the profiles it depends on.
- `ro.bluetooth.leaudio_switcher.supported` makes Developer options > "Disable Bluetooth LE
  audio" work as a master switch. A change of that switch takes effect after a reboot.
- `log.tag.CheckLeaudioSupport=VERBOSE` is a test hook in Settings. Without it, Settings hides
  the per-headset "LE Audio" switch for headsets that are not Xiaomi's own.

The module does not set `persist.bluetooth.leaudio.bypass_allow_list`. That is the Developer
options switch "Bypass Bluetooth LE Audio Allowlist", and it is yours to decide. While it is
on, a newly paired LE Audio headset uses LE Audio from the start and its classic profiles are
disabled. Settings resets the switch when Developer options are turned off; headsets that are
already paired keep what they have.

Before it installs, the module checks the device name, the Android version, the vendor's LE
Audio mode property and the presence of MediaTek's Bluetooth audio HAL 2.2, and refuses to
install if one of them is missing. It replaces no files.

## The six hooks

All six log under the tag `LeAudioFix`:

```sh
adb logcat -s LeAudioFix
```

| Hook | Runs in | Logs when it is in place | Logs when it has acted |
| --- | --- | --- | --- |
| `LatencySwitchHook` | Settings | `Ready; the low-latency switch is hooked when a headset page opens` | `Low latency mode turned on over LE Audio` (or `off`) |
| `GameModeExitHook` | Bluetooth | `Ready; half-done low-latency exits will be completed` | `Completed a low-latency exit: game-mode properties cleared` |
| `RecordStopHook` | System server | `Ready; call sessions of finished LE Audio recordings will be ended` | `Ended the call session of a finished recording` |
| `CallModeExitHook` | Bluetooth | `Ready; call-mode exits that the stack skips will be completed` | `Completed a call-mode exit: native call flag cleared` |
| `MediaKeyPlayersHook` | Bluetooth | `Ready; 1 more player(s) will get media buttons as key events over LE Audio` | `Key events over LE Audio for: com.audible.application` |
| `LeAudioReconnectHook` | Bluetooth | `Ready; LE Audio devices are reconnected in the background after a failed connection attempt` | `A connection attempt failed; background reconnection armed for the device ending XX:XX` |

Each hook is installed on its own. One that does not find its classes, fields or methods logs
an error that starts with `Could not`, with the reason, and leaves the others alone.

### `LatencySwitchHook`: the "Low latency mode" switch does nothing on LE Audio

On a headset's Bluetooth page the switch is not greyed out, but taps are ignored while the
headset is connected over LE Audio. Its change listener stores the new value only when classic
A2DP is connected, or when `LocalBluetoothProfileManager.isTbsProfileEnabled()` returns true.
That check requires the hardware region `ro.boot.hwc` to be `CN`; this phone reports `GL`.

The hook lets the original listener run first. If the stored value did not change and the
headset has a connected LE Audio device, it does what the listener's own branch would have
done: store the value, update the checkbox, and start the page's timer that re-enables it.
The check itself is left alone, because about fifty other places in Settings use it for
Xiaomi's own headsets.

When a headset page opens for the first time, the hook also logs `Low-latency switch hooked in
<class>`. Verified on the phone by flipping the switch both ways on LE Audio: the stored value
followed each time.

### `GameModeExitHook`: the game-mode property is never cleared

When low-latency ("game") mode starts, the Bluetooth app sets
`vendor.bluetooth.performance.game=true` and takes a PowerHAL performance lock. The regular
way out clears both. But when the active device goes away while the mode is on (buds into the
case, out of range, or the headset switched between classic and LE Audio), one branch only
marks the mode as off internally. The property then stays `true`, and the LE Audio stack keeps
choosing its low-latency game configuration for everything, at 80 kbit/s per channel instead
of the 96 kbit/s of the media configuration.

The hook watches that branch. When it has turned the mode off, the hook clears both game
properties and releases the lock, under the same monitor the Bluetooth app uses for its own
mode changes, so it cannot undo a fresh entry. It also clears the properties when the
Bluetooth process starts (`Bluetooth started: game-mode properties cleared`), because a
property outlives the process.

Verified on the phone by reproducing the bug five times in a row: each time the stock code
left the exit half done and the hook completed it, and the property read `false` afterwards.
The same sequence without the hook had left it `true`.

### `RecordStopHook`: music stays on the call configuration after a recording

When an app records from an LE Audio headset (a voice chat, dictation, a voice note),
MediaTek's audio service extension starts a "virtual call", so that the headset switches to a
two-way configuration. Two defects keep that call from ending on vendor images at API level 33
or lower:

1. The stop path looks the session's client up by the uid of the recording app. The client
   was registered under a uid derived from the process that delivered the recording event,
   which is the system server or the audio server. The lookup finds nothing, and the code
   falls through to the branch meant for newer vendor images, which does nothing here.
2. A stop event whose recording no longer resolves to a device is dropped before the stop
   path is reached. That happens when an app clears its communication device before it stops
   its recorder, and when the headset has gone away. The app then stays listed as recording.
   Its session is not ended, and its next recording starts none and gets no microphone stream.

Either way the headset stays in call mode: music plays on the call configuration, 32 kHz in
both directions, until the LE Audio link goes away or Bluetooth is switched off and on.

The hook remembers each session client together with the process id it was registered under.
When the stock code reaches its dead branch, the hook stops those clients through the routine
the stock code was trying to reach. It also watches the entry point of the recording callback
and hands a dropped stop event to the stop path, logging `A recording stopped without a
device; passing the stop on`.

Verified on the phone with voice sessions over the buds. The session ended a few milliseconds
after the recording stopped, the native call flag was clear, and music was back on the media
configuration. In a later run of six recordings, two stop events arrived without a device and
were passed on.

Not covered: a recording that ends while an app holds a call or communication audio mode. The
stock code keeps the session for that call and has no later stop on this vendor level.
`CallModeExitHook` clears the flag when the headset goes away.

### `CallModeExitHook`: the native call flag outlives the call

MediaTek's LE Audio stack keeps a native "in call" flag. While it is set, every stream uses
the call configuration, music included. The Bluetooth app sets the flag for one of three
reasons (a modem call, a virtual call, voice recognition) and several paths give up the reason
without clearing the flag:

- a virtual-call stop that arrives while Telecom still lists a call returns early, and nothing
  completes it when the call is gone;
- when the headset goes away, the call reasons are dropped, but the native call is only
  stopped if a device is still in the "audio on" state, which it no longer is;
- a disconnect has the same condition.

The native stack also keeps a second flag for recordings at 48 kHz or more, which the plain
stop that the audio service sends does not clear.

Half a second after any of these paths has run, the hook checks: a native call was started,
it was not stopped, no reason is left, and Telecom lists no call. Then it stops the call and
restores the active device, as the stock stop path does. A native stop without a running LE
Audio client would abort the Bluetooth process, so the hook only acts while Bluetooth is on
and the native side reports itself initialised.

When the stack skips a stop because a call is still listed, the hook logs `The stack skipped a
virtual-call stop because a call is still listed; it will be completed when the call list is
empty`. Verified on the phone by closing the case lid during a voice session, twice: each time
the stock code skipped its stop and the hook completed it half a second later. Ordinary phone
calls over the buds ended correctly without the hook having to act.

### `MediaKeyPlayersHook`: previous and next change the chapter in Audible

Over classic Bluetooth a headset button reaches the player as a media key event, and the
player decides what it means. Audible turns "next" and "previous" into a jump forward or
back. Over LE Audio the button arrives as a Media Control Service request, and the Bluetooth
app's `MediaControlProfile` calls the player's skip control directly. Audible treats that as
a change of chapter.

The phone's `MediaControlProfile` can also send the key event that classic Bluetooth would
send. It does so only for players on a built-in list, and that list holds a single app. The
hook adds players to the list when the object is created: `com.audible.application` in this
version, the constant `KEY_EVENT_PLAYERS`. Everything after that is stock code. The list is
read on every request, so no method has to be hooked. For a listed player the stock code also
takes the playback state that it reports to the headset from another source, the player list
that AVRCP uses.

The hook logs `Key events over LE Audio for: com.audible.application` each time the Bluetooth
app creates the object, normally once per Bluetooth start. A button press that took the new
route shows in the Bluetooth app's own log, tag `MediaControlProfile`, as
`sendAvrcpControlKeyEvent: keycode=75` for next and `keycode=76` for previous.

New in version 1.5.0. Verified on the phone (build OS2.0.219.0.VLQMIXM) on 2026-12-09 with
the buds on LE Audio: three presses of previous and next arrived as Previous Track and Next
Track requests, each left as a key event to Audible in the same millisecond, and each moved
the playback position by about 20 seconds within the same track.

### `LeAudioReconnectHook`: one earbud connects, the other tries to pair

The stack keeps a background connection open for bonded LE Audio earbuds, so that it connects
them as soon as they come out of their case. Whether it does so depends on a flag that it
stores for each device. The flag is cleared when a connected headset is disconnected on
request, from Settings for example. A connection attempt for a device without the flag (seen
after a reboot, and after a tap on the headset in Settings) ends after 30 seconds if the
earbuds are not there, and the stack then leaves them disconnected and stops trying. Taken out
of the case later, the earbuds are not connected. The headset then advertises as a new device,
and Google's Fast Pair offers to pair it; its "Connect" button brought back one earbud only.

The stock code already has the call that opens the background connection. When a headset's LE
Audio connection policy is set to "allowed", `LeAudioService` calls
`setEnabledState(device, true)`, and the native client opens a background connection for
every disconnected earbud of the set. The hook makes that call after a failed attempt, when
the state machine's `Connecting` state learns that the stack has the device disconnected. It
waits a second, and it acts only if Bluetooth is on, the native client is ready, the device is
still disconnected and LE Audio is still allowed for it. A disconnect that the user asks for
takes another path, so a headset that you disconnect stays disconnected until you connect it
again.

The hook logs `A connection attempt failed; background reconnection armed for the device
ending XX:XX` once per earbud. The stack's own log, tag `bluetooth`, then shows
`DISCONNECTED (0x00) --> CONNECTING_AUTOCONNECT (0x07)` for the earbuds of the set.

New in version 1.6.0. Verified on the phone (build OS2.0.219.0.VLQMIXM) on 2026-12-21. With the
flag cleared and the earbuds in their closed case, a tap on the headset in Settings timed out
after 30 seconds. A second later the hook logged its line, and in the same millisecond the
stack opened background connections for both earbuds. When the case was opened four minutes
later, both earbuds were connected within two seconds. In the same situation without the hook,
captured on 2026-12-14, the stack left them disconnected.

### Checking the state by hand

```sh
adb shell dumpsys bluetooth_manager | grep -a -E "currentlyActiveGroupId|active configuration name|      state: "
```

With the JBL, music should run on `DualDev_OneChanStereoSnk_48_4_High_Reliability`. A name
that ends in `OneChanStereoSrc_32_2_Low_Latency` while only music plays means the headset is
stuck in call mode. `MTK_DualDev_OneChanStereoSnk_48_2_1` outside a game means the game-mode
property is stuck.

## Requirements

- A Xiaomi 12T (`plato`) on HyperOS 2 / Android 15. The KernelSU module refuses other devices.
  Four hooks were written against build OS2.0.217.0.VLQMIXM and also install on
  OS2.0.219.0.VLQMIXM; `MediaKeyPlayersHook` was written against 219.
- KernelSU or KernelSU Next for `module/`. Other root solutions that install modules the same
  way may work; they are untested.
- For `settings-hook/`, an Xposed framework that implements the libxposed API. The module
  declares API 101 as its minimum and is built against 102; it has only been run on Vector 2.2.
- An LE Audio headset. Some headsets need their LE Audio mode switched on in the maker's app
  first; the JBL restarts when you do.

## Install

1. Get the module zip and the APK from [Releases](../../releases), or build them as
   described under [Build it yourself](#build-it-yourself).
2. Install the zip as a module in the KernelSU manager and reboot.
3. Either turn on Developer options > "Bypass Bluetooth LE Audio Allowlist" and pair the
   headset, or pair it first and turn on "LE Audio" on its Bluetooth page. A headset that was
   paired earlier stays on the classic profiles until you turn on its "LE Audio" switch or
   pair it again with the bypass on.
4. Check with the module's Action button. It prints the properties, both Developer options
   switches and the state of the LE Audio group.
5. Install the APK. In the Xposed framework's manager, enable "LE Audio Settings Fix" for the
   three recommended targets: System Framework (`system`), Settings (`com.android.settings`)
   and Bluetooth (`com.android.bluetooth`).
6. Reboot. The system server hook only loads when the Android framework starts; a soft reboot
   is enough. `adb logcat -s LeAudioFix` then shows the lines from the table above.

On the test phone the last two steps were done from a root shell with Vector's command line:

```sh
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell su -c '/data/adb/modules/zygisk_vector/cli modules enable io.github.thesingular.leaudiofix'
adb shell su -c '/data/adb/modules/zygisk_vector/cli scope set io.github.thesingular.leaudiofix system/0 com.android.settings/0 com.android.bluetooth/0'
```

## Roll back

1. **Per headset.** On its Bluetooth page, turn "LE Audio" off, or turn "Media audio" on. The
   headset is back on the classic profiles. Do this for every LE Audio headset before the
   steps below. A headset that is still set to LE Audio when the feature goes away can be
   expected to have no audio profile left until it is paired again (not tested).
2. **The hooks.** Disable the module in the framework's manager and reboot. Then, if you like,
   `adb uninstall io.github.thesingular.leaudiofix`.
3. **LE Audio as a whole.** Disable or remove `leaudio_enable` in the KernelSU manager, or run
   `adb shell su -c '/data/adb/ksud module uninstall leaudio_enable'`, and reboot. The
   properties are back at Xiaomi's values: none of them is persistent, and the module
   replaces no files.
4. **Optional.** Turn off "Bypass Bluetooth LE Audio Allowlist" in Developer options.

## Known issues

None open. The one reported so far, "sometimes only one earbud connects, and the other one
tries to pair" (reported on 2026-12-09, captured in a log on 2026-12-14), came from the phone's
Bluetooth stack and is fixed in version 1.6.0 by
[`LeAudioReconnectHook`](#leaudioreconnecthook-one-earbud-connects-the-other-tries-to-pair).
The phone's own clean-up of LE Audio pairings (at every Bluetooth start, `AdapterService`
unpairs an LE-only LE Audio device that has no stored services) was not involved: in three days
of logs it ran at each Bluetooth start and removed nothing.

## Limits

- **One phone, one firmware build, one headset.** The hooks find classes, fields and methods
  of that build by name. Another build may have renamed them; the affected hook then logs its
  `Could not` error and does nothing. Nothing here has been tried on another device.
- **LE Audio or classic, per headset.** Dual mode is off on this phone
  (`persist.bluetooth.enable_dual_mode_audio`). Turning on "Media audio" or "Call audio" on a
  headset's page turns LE Audio off, and the reverse. The JBL also offers only SBC and AAC,
  not LDAC, while its own LE Audio mode is on.
- **Calls and recordings run at 32 kHz.** The stack's list of two-way configurations has no
  entry with 48 kHz in both directions. This is the list's choice, not a limit of the codec.
- **No broadcast (Auracast).** Do not set `bluetooth.profile.bap.broadcast.source.enabled` on
  this phone. It makes the stack start its broadcast source, which in Android 15 checks the
  Bluetooth audio HAL first and aborts the Bluetooth process with a fatal error if the HAL
  cannot do broadcast; the HIDL audio HAL of this phone cannot. This follows from the source
  code and was deliberately not tried.
- **Third-party headsets are not on Xiaomi's allowlist.** They get LE Audio through the
  Developer options bypass or the per-headset switch, as described under Install.
- **What the hooks leave open.** A recording that ends while an app holds a call mode (see
  `RecordStopHook`). The case of `CallModeExitHook` in which a stop arrives while Telecom
  still lists a call has only run in the simulation; it needs a VoIP app that registers its
  calls with Telecom.
- **A hook in the system server runs in the process everything else depends on.** Every hook
  catches its own errors, and this one has run on the test phone without a crash, but treat
  it with the care that deserves.

## Build it yourself

```sh
# KernelSU module: the zip is the four files of module/
mkdir -p dist && (cd module && zip -r ../dist/leaudio_enable_v1.0.zip .)

# LSPosed module
cd settings-hook
./gradlew :app:assembleRelease   # writes app/build/outputs/apk/release/app-release.apk
```

The Gradle build needs JDK 17 or newer and an Android SDK with platform 36. Point it at the
SDK with `ANDROID_HOME` or with `sdk.dir` in `settings-hook/local.properties`. The first build
downloads Gradle and the dependencies; later builds also work with `--offline`.

The release build is signed with the debug key of the machine that builds it, because no
keystore belongs in this repository. An APK built on another machine therefore cannot update
one that is already installed: uninstall the old one first. The APKs under Releases all come
from the same machine and update each other.

### Simulation

```sh
settings-hook/sim/run.sh
```

It compiles `RecordStopHook`, `CallModeExitHook`, `MediaKeyPlayersHook` and
`LeAudioReconnectHook`, unchanged, against small models of the stock classes and a stand-in for
the Xposed framework, and runs 41 scenarios with 167 checks: clean ends, the skipped stops
described above, Bluetooth switching off, a missing native client, a new call that arrives
before the check, both native flags, stop events with and without a device, a second
recording app, a stock routine that throws, players on and off the key-event list, failed
connection attempts, an earbud that connects in the meantime, LE Audio switched off, repeated
failures, and control runs without a hook that reproduce the bugs. Calls that a stock method
makes to itself are not routed through the hooks, which matches the worst case on the phone,
where such calls can be compiled into their callers.

The models are not the firmware's code. Each one is a few lines that reproduce the behaviour
described above, under the names the hooks look up; that behaviour was established by
analysing the firmware and the phone's logs. The simulation therefore tests the hooks' logic,
not the phone. It needs a JDK and the libxposed API in the Gradle cache, so build the module
once first.

## Licence

MIT, see `LICENSE`. The hooks refer to classes and methods of the phone's firmware by name.
None of the firmware's code is part of this repository.
