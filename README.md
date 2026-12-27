# Multi BMS Monitor

An Android app that shows several JK BMS (Jikong battery management systems) side by side, live over Bluetooth.

<p>
  <img src="docs/discharging.png" width="260" alt="Two batteries discharging, current shown in large figures">
  <img src="docs/warning.png" width="260" alt="A warning raised by one of the batteries">
  <img src="docs/dark.png" width="260" alt="Dark mode">
</p>

*Screenshots show sample data.*

## Features

- Several batteries on one screen, with the charge or discharge current as the main figure
- Charge level and time until full or empty
- Voltage, temperatures, balancer, cycles, health and BMS warnings
- Cell voltages, with deviations drawn on one scale for all batteries
- Read-only: the app never changes BMS settings. Use the manufacturer's app for that.
- Frees the BMS when you leave: a BMS accepts only one Bluetooth connection at a time, so the app disconnects as soon as the screen turns off or the app goes to the background
- English and German, light and dark mode
- No account, no ads, no internet permission

## Requirements

- Android 10 or later. Android 10 and 11 only allow Bluetooth scans with location access, so the app asks for it there. It is only needed to find new batteries, and the app does not read your position.
- A JK BMS with firmware 11 or later (data format "JK02 32S"). Older firmware is detected and not shown, because it uses a different format.

Tested on a Pixel 9 Pro (Android 17) with a JK_B1A8S20P (firmware 11.55) and a JK_B2A8S20P (firmware 19.07), both on 4-cell LiFePO4 packs. Other models may work but have not been tried. On Android 10, permissions and tablet layout were checked in an emulator, not yet with a real BMS.

## Install

Download `multi-bms-monitor.apk` from the [latest release](https://github.com/matztam/multi-bms-monitor/releases/latest) and open it on your phone. Android asks you to allow installing apps from this source.

## Build

You need a JDK (17 or later, including `javac`) and the Android SDK.

```sh
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

For a signed release, set `KEYSTORE_FILE`, `KEYSTORE_PASSWORD` and `KEY_ALIAS`, then run `./gradlew assembleRelease`.

Debug builds can show the main screen with sample data, without a BMS. Cases: `alarm`, `unreachable`, `connecting`, `one`, `three`, `five`, `off`.

```sh
adb shell am start -S -n io.github.matztam.multibmsmonitor/.SampleActivity --es case alarm
```

## How it works

JK BMS do not broadcast measurements, so the app has to connect. It subscribes to characteristic `FFE1` of service `FFE0`, sends the two read commands `0x97` (device info) and `0x96` (live data), and then receives 300-byte frames several times a second. The parser is in [`Protocol.kt`](app/src/main/java/io/github/matztam/multibmsmonitor/Protocol.kt).

## Disclaimer

This is an independent project, not affiliated with or endorsed by Jikong. Do not rely on it as a safety device.

## License

[PolyForm Noncommercial 1.0.0](LICENSE.md): free to use, change and share for any noncommercial purpose.

The bundled font Archivo is licensed under the SIL Open Font License, see [`ARCHIVO-OFL.txt`](ARCHIVO-OFL.txt).
