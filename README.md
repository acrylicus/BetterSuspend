# BetterSuspend

[English](./README.md) · [繁體中文 (台灣)](./README.zh-TW.md)

Lets an AYN Thor sleep properly with the lid closed, without Android killing the game you left open.

![Battery used per hour while asleep with a game suspended](docs/battery.png)

| | |
|---|---|
| ![Home](docs/screens/home.png) | ![Sleep settings](docs/screens/sleep.png) |
| ![Lid and dock](docs/screens/lid.png) | ![Stats: timeline of sleep and screen-on time](docs/screens/stats.png) |
| ![Apps: any app kept running or closed while asleep](docs/screens/apps.png) | ![First open](docs/screens/setup.png) |

## Install

1. Download the APK from the [latest release](https://github.com/acrylicus/BetterSuspend/releases/latest) and install it, or add BetterSuspend to [Obtainium](https://github.com/ImranR98/Obtainium):

   [<img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" alt="Get it on Obtainium" height="48">](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/acrylicus/BetterSuspend)
2. Open it, tick **I understand…**, then pick **Use recommended settings** (or set it up yourself).
3. Leave your game on the top screen and close the lid.

No rooting needed: it uses the Thor's built-in root service (the one behind Settings > Advanced > Run script as Root). That service is blocked while **Force SELinux** is on, so if the app says it has no root access, turn Force SELinux off. The app's Home screen says why it can't get root. [Shizuku](https://github.com/RikkaApps/Shizuku) works too (Settings > Root access in the app).

Switch it off in the app before uninstalling; that puts everything back to stock.

**Updates:** when there's a new version, the app shows what's new and offers to install it. If you installed it with Obtainium, Obtainium tells you instead. Either way it's the same signed APK, so you can switch between the two.

**The previous version**, [0.3.0](https://github.com/acrylicus/BetterSuspend/releases/tag/v0.3.0), is just the sleep fix with none of the extras. To go back to it from 1.0, uninstall first.

## What it does

A few seconds after the screen turns off, it puts the Thor into deep Doze (AYN ships with Doze turned off), and ends it when the lid opens. It also blocks the two things that kill a suspended game in deep Doze on the Thor: Qualcomm's idle-time app recompile and Doze maintenance windows. It adds itself to AYN Game Assistant's whitelist, so the assistant's app cleaning doesn't stop it.

On top of that, all optional:

- **While asleep:** Wi-Fi, Bluetooth, location and background scanning off, Battery Saver on, and optionally Google Play services held until wake. Only what it changed is put back on wake.
- **Lid and dock:** straight back to sleep if a button wakes it under a closed lid; sleep when the monitor is unplugged with the lid closed; Power puts a docked Thor to sleep; Charging Separation off while the lid is closed.
- **Apps:** pick any installed app to keep running while asleep (notifications, downloads) or to close when it sleeps. Also pauses Syncthing-Fork, BasicSync, RAOfflineProxy, Tailscale, RootlessJamesDSP and Key Mapper, with optional syncs.
- **Stats:** a timeline of sleep and screen-on time, coloured by how fast the battery went, from one day to three months.
- **After each sleep:** a summary notification with time asleep, battery used, what woke it and which apps' alarms did.
- **Safety:** a warning when an app keeps the Thor awake with the screen off (a game that leaves its sound running, say) or the battery goes fast while asleep, with the option to close that app after 30 minutes to 2 hours; power off at 3, 5 or 10 % while asleep, instead of running down to empty.
- **Updates:** checks GitHub for new releases.

## Notes

- Tested on one Thor, firmware 1.0.0.377. After a firmware update it stays paused until you switch it on again.
- The app pausing is new in 1.0 and less tested than the sleep fix.
- Use at your own risk. It changes system settings with root. It can't damage the device, and switching it off undoes everything.
- Thanks to [SleepManager](https://github.com/Baggio94/SleepManager) for the ideas behind several 1.0 features.

## Build

`./gradlew assembleRelease` with JDK 17 and the Android SDK (platform 34).

MIT licence.
