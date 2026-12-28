# Multi BMS Monitor

An Android app that shows several battery management systems (BMS) side by side, live over Bluetooth. It supports JK (Jikong) and, experimentally, 13 other types, also mixed.

<p>
  <img src="docs/overview.png" width="260" alt="Profile with three batteries of two makes, current shown in large figures">
  <img src="docs/warning.png" width="260" alt="A warning raised by one of the batteries">
  <img src="docs/dark.png" width="260" alt="Dark mode">
</p>

*Screenshots show sample data.*

## Features

- Several batteries on one screen, with the charge or discharge current as the main figure
- Charge level and time until full or empty
- Voltage, temperatures, balancer, cycles, health and BMS warnings
- Cell voltages, with deviations drawn on one scale for all batteries
- Profiles group batteries that belong together, for example those of a boat, a camper and a house. The app opens the profile whose batteries are nearby.
- Read-only: the app never changes BMS settings. Use the manufacturer's app for that.
- Frees the BMS when you leave: a BMS accepts only one Bluetooth connection at a time, so the app disconnects as soon as the screen turns off or the app goes to the background
- English and German, light and dark mode
- No account, no ads, no internet permission

## Requirements

- Android 10 or later. Android 10 and 11 only allow Bluetooth scans with location access, so the app asks for it there. It is only needed to find new batteries and to choose the profile automatically, and the app does not read your position.
- A supported BMS:

| BMS | Also in batteries by | Status |
|---|---|---|
| JK (Jikong), firmware 11 or later | | **Tested** with a JK_B1A8S20P (firmware 11.55) and a JK_B2A8S20P (firmware 19.07) |
| JK, older firmware from hardware version 6 | | Experimental |
| JBD (Jiabaida) | Xiaoxiang, Overkill Solar, LLT, Liontron, Bulltron, Ultimatron and many more | Experimental |
| Daly, both protocol variants | | Experimental |
| Redodo | LiTime, Power Queen | Experimental |
| Topband | Ective, Wattstunde | Experimental |
| LiPower | Ective | Experimental, reports no cells |
| PowerXtreme | | Experimental |
| E&J | Supervolt v1, some CHINS, Meritsun, Volthium, AG | Experimental |
| ANT, both generations | | Experimental |
| Seplos V2 and V3 | | Experimental |
| ECO-WORTHY with BW02 module | DCHOUSE | Experimental |
| TDT | Wattcycle | Experimental |
| Renogy, also Pro | | Experimental |

Experimental means: written from the protocol, checked against recorded data and tried over Bluetooth with a simulated BMS, but never with a real device. Brands change suppliers, so the list of batteries is only a hint. Devices with a Bluetooth password are not supported.

If the app guesses the wrong make, open "Manage batteries", edit the battery and choose another one. If values are wrong or missing, use "Share log" in the same place and [open an issue](https://github.com/matztam/multi-bms-monitor/issues). The log contains raw data and may include the serial number of the BMS.

Used on a Pixel 9 Pro (Android 17) and a Galaxy Tab A 10.5 (Android 10).

## Install

Download `multi-bms-monitor.apk` from the [latest release](https://github.com/matztam/multi-bms-monitor/releases/latest) and open it on your phone. Android asks you to allow installing apps from this source.

## Build

You need a JDK (17 or later, including `javac`) and the Android SDK.

```sh
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

For a signed release, set `KEYSTORE_FILE`, `KEYSTORE_PASSWORD` and `KEY_ALIAS`, then run `./gradlew assembleRelease`.

Debug builds can show the main screen with sample data, without a BMS. Cases: `alarm`, `mixed`, `silent`, `unreachable`, `connecting`, `one`, `three`, `five`, `off`.

```sh
adb shell am start -S -n io.github.matztam.multibmsmonitor/.SampleActivity --es case alarm
```

## How it works

The BMS do not broadcast measurements, so the app has to connect. Each make has a driver without Android code, which holds its read commands and parser; see [`Bms.kt`](app/src/main/java/io/github/matztam/multibmsmonitor/Bms.kt) for the list and [`Redodo.kt`](app/src/main/java/io/github/matztam/multibmsmonitor/Redodo.kt) for a short example. [`Detection.kt`](app/src/main/java/io/github/matztam/multibmsmonitor/Detection.kt) recognizes the make from what a device broadcasts. A test makes sure that drivers only send known read commands.

The protocols of all makes except JK are based on [aiobmsble](https://github.com/patman15/aiobmsble), Copyright (c) Patrick Loschmidt, [Apache License 2.0](http://www.apache.org/licenses/LICENSE-2.0), as are the recordings used in the tests. They were rewritten in Kotlin and changed. Many thanks for this work!

## Disclaimer

This is an independent project, not affiliated with or endorsed by any BMS or battery manufacturer. Do not rely on it as a safety device.

## License

[PolyForm Noncommercial 1.0.0](LICENSE.md): free to use, change and share for any noncommercial purpose.

The bundled font Archivo is licensed under the SIL Open Font License, see [`ARCHIVO-OFL.txt`](ARCHIVO-OFL.txt).
