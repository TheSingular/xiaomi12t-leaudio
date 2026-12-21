# Changelog

What changed, newest first. The version numbers are those of the LSPosed module
`io.github.thesingular.leaudiofix` in `settings-hook/`. The KernelSU module `leaudio_enable` in
`module/` has been at version 1.0 throughout, and every release contains it.

A date is the day a version was built and installed on the test phone. Versions 1.0.0 to 1.4.0
were built on one day, while the defects were found one after another.

## [1.6.0] - 2026-12-21

### Added

- `LeAudioReconnectHook` (Bluetooth): after a failed connection attempt to LE Audio earbuds,
  the phone keeps reconnecting them in the background, so they connect when they come out of
  their case. Until now the stack stopped trying when the earbuds had lost their stored
  reconnect flag, and after a manual connection only one earbud came back. The hook makes the
  stock call that a change of the LE Audio policy to "allowed" makes. Verified on the test
  phone.
- Simulation: scenarios for the new hook, 41 scenarios and 167 checks in all.

## [1.5.0] - 2026-12-09

### Added

- `MediaKeyPlayersHook` (Bluetooth): over LE Audio, the headset's previous and next buttons
  reach Audible as media key events, as they do over classic Bluetooth. Audible now jumps back
  and forward instead of changing the chapter. The hook adds Audible to the Bluetooth app's own
  list of players that get key events. Verified on the test phone.
- Simulation: scenarios for the new hook, 34 scenarios and 149 checks in all.

## [1.4.0] - 2026-12-02

Published on 2026-12-09, after 1.5.0, as a record of the build that ran on the test phone from
2 to 9 December.

### Changed

- `RecordStopHook` also ends the call session of a recording whose stop event arrives without a
  device. The audio service drops such an event before its own stop handling. It happens when
  an app clears its communication device before it stops its recorder, and when the headset
  has gone away. Until now the session then stayed open, and the app's next recording over the
  headset got no microphone stream. Verified on the test phone with six recordings, two of
  which stopped without a device.
- Simulation: 30 scenarios and 132 checks, including a control run that reproduces the defect.

## [1.3.0] - 2026-12-02

Not published.

### Added

- `RecordStopHook` (system server): ends the LE Audio call session that the audio service
  starts for a recording, once the recording stops. The stock stop path looks the session up
  under the wrong uid and never ends it, so music stayed on the call configuration afterwards.
  The module's targets now include the system framework. Verified on the test phone.
- An off-device simulation of `RecordStopHook` and `CallModeExitHook` in `settings-hook/sim`.

### Changed

- `CallModeExitHook` also clears the native stack's second call flag, which a recording at
  48 kHz or more sets and a plain stop leaves set. Verified on the test phone with this version,
  the first one in which the hook ran there.

## [1.2.0] - 2026-12-02

Not published. Replaced by 1.3.0 twelve minutes after it was installed; its new hook never ran
on the phone.

### Added

- `CallModeExitHook` (Bluetooth): clears the native "in call" flag when the Bluetooth app gives
  up the reason for a call without stopping it, for example when the headset goes away during
  a voice session. Without it, music stayed on the call configuration until Bluetooth was
  switched off and on.

## [1.1.0] - 2026-12-02

Not published.

### Added

- `GameModeExitHook` (Bluetooth): when low-latency mode ends because the headset went away,
  clears the game-mode property and releases the performance lock that the Bluetooth app
  leaves behind. The LE Audio stack then stops using its game configuration for everything.
  The module's targets now include the Bluetooth app. Verified on the test phone.

## [1.0.0] - 2026-12-02

Not published.

### Added

- The KernelSU module `leaudio_enable` 1.0: the eight system properties that switch LE Audio
  on. Verified on the test phone the same morning, after a reboot.
- `LatencySwitchHook` (Settings): makes the "Low latency mode" switch on a headset's Bluetooth
  page work while the headset is connected over LE Audio. Verified on the test phone.
