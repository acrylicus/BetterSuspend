# BetterSuspend

Lets an AYN Thor sleep properly with the lid closed, without Android killing the game you left open.

![Battery used per hour while asleep with a game suspended](docs/battery.png)

## Install

1. Download the APK from [Releases](https://github.com/acrylicus/BetterSuspend/releases/latest) and install it.
2. Open BetterSuspend, tick **I understand…**, then turn on **Enable BetterSuspend**.
3. Leave your game on the top screen and close the lid.

It gets root through the Thor's built-in root service (the one behind Settings > Advanced > Run script as Root), so there is nothing else to set up. [Shizuku](https://github.com/RikkaApps/Shizuku) works too: Advanced > How BetterSuspend gets root.

Switch it off in the app before uninstalling; that puts everything back to stock.

## What it does

A few seconds after the screen turns off, it puts the Thor into deep Doze (AYN ships with Doze turned off), and it ends Doze when the lid opens. It also blocks the two things that kill a suspended game in deep Doze on the Thor: Qualcomm's idle-time app recompile and Doze maintenance windows. It adds itself to AYN Game Assistant's whitelist, so the assistant's app cleaning doesn't stop it.

## Notes

- Tested on one Thor, firmware 1.0.0.377. After a firmware update it stays paused until you switch it on again.
- Moving the Thor can wake it out of Doze; BetterSuspend puts it straight back.
- Use at your own risk. It changes system settings with root. It can't damage the device, and switching it off undoes everything.

## Build

`./gradlew assembleRelease` with JDK 17 and the Android SDK (platform 34).

MIT licence.
