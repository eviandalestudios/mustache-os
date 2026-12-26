# Mustache OS

A kiosk launcher that turns a cheap Android music player into a kid-proof Spotify player. No root, no custom ROM. I built it for my kid's HiFi Walker G7; it's a home screen with one big Spotify button, plus optional tiles for [Twirl](https://github.com/eviandalestudios/FM1-TWIRL) and Yoto when those apps are installed.

**Tested on:** HiFi Walker G7 (Android 9 / API 28). **Should work on:** any Android 9+ phone or player, but only the G7 has been tried. The G7-specific bits are small: the nav-bar trick in `tools/provision.ps1` and the walkthrough in INSTALL.md.

**Setup:** Mustache OS makes itself the *device owner*, so it installs on a factory-reset player with no Google account. Two easy ways: scan a QR code during setup (no PC), or the one-click Windows installer.

## How it works

| Layer | Mechanism |
|---|---|
| Only the allowed apps can run | `setLockTaskPackages([self, the apps on the home screen])` + `startLockTask()`: no Recents, no quick settings. Android's Settings is let in only for the moments Maintenance opens it. From Android 11 an allowed app also can't open another app's screens inside itself (a browser page, a share sheet) |
| Home button → us | `addPersistentPreferredActivity(HOME)` |
| No new apps from the player | `DISALLOW_INSTALL_UNKNOWN_SOURCES`, and the Play Store can't come to the front outside **Install or update apps**. (A grown-up can still send an app from Google Play on their own phone; it only shows up once they tick it under **More apps**) |
| Apps don't help themselves | Android never asks the child for a permission (`PERMISSION_POLICY_AUTO_DENY`). Apps on the home screen get notifications and Bluetooth headphones. Everything else an app asks for (microphone, camera, files, nearby devices, location, contacts and so on) is off until a grown-up turns it on for that app: Maintenance > **What apps may use**, or the parent phone |
| Vendor bloat gone | `setApplicationHidden()` on everything not allow-listed (reversible) |
| Volume limit | Maintenance > **Volume limit** (or the parent phone); a small service turns the volume back down when it goes over |
| Maintenance | tap the top-right corner 5x fast, or long-press the status line; you set a 6-digit PIN on first entry |

**Tablets:** the same screens drawn larger, upright or sideways, with a grid of app tiles. Follows the tablet's auto-rotate setting. Small players stay upright.

**Light or dark:** the player is dark; Maintenance > **Light or dark** makes it light. Mustache OS Parent Controls follows the phone's own dark mode.

**More apps:** Maintenance > **Install or update apps**, install from the Play Store, then Maintenance > **More apps** and tick it. It gets a tile on the home screen and runs inside the lock like Spotify does. The parent phone can tick the same list.

Two modes, toggled from Maintenance:

- **Shell** (default) — black screen, clock, one green tile, Wi-Fi and Bluetooth buttons (Mustache OS's own simple pages; Android's full settings stay behind the PIN). Spotify opens on tap.
- **Passthrough** — the launcher is invisible; it immediately re-opens Spotify whenever it appears. Pure appliance.

## Parent phone (Mustache OS Parent Controls)

`parent/` is an Android app for a grown-up's phone that controls the player:

- choose which apps are on the player
- daily limits for weekdays and weekends, a limit per app, and a bedtime
- pause it now, or give extra time
- see what was used and when (the player keeps 14 days)
- set a volume limit
- decide per app what it may use: microphone, camera, files, location and so on (all off to begin with)
- do Maintenance from the phone (see below)
- see when the player's clock is in another time zone than the phone, and put it right (bedtime and the daily limit go by the player's clock)

**Pair:** on the player, Maintenance > **Parent phone** shows a code. In Mustache OS Parent Controls tap **Scan the code**. The code works for one phone, only while that screen is open. Anyone who scans it controls the player.

**How they talk:** directly, over the home Wi-Fi. Bluetooth is a switch in the app (This player > Bluetooth), for when there is no shared Wi-Fi. It needs Android 12 or newer on the phone: older Android asks for location before an app may use Bluetooth this way, and the app doesn't. There is no server and no account. Everything is encrypted with a key that is only in the code on the player's screen, and the rules and the log stay on the two devices.

**Maintenance from the phone:** restart the player, install apps, unlock it for 10 minutes, turn the PC connection on or off, set a new PIN, join a Wi-Fi network, choose the main app, the home screen and the light look, and turn Find my player on or off. It goes the same way as everything else: over the home Wi-Fi, or Bluetooth if that switch was on already. Installing apps, unlocking, the PC connection and a new PIN ask for the phone's own fingerprint or PIN first, and a phone without a screen lock can't do them. These are never kept for later: if the player can't be reached, nothing happens. Updating Mustache OS is only on the player: Google Play doesn't let a parental control app install apps from outside the store. Android's own settings, connecting another phone and uninstalling Mustache OS also stay on the player.

**Sample player:** the first screen has **Try a sample player**, a pretend player inside the app. Every page works with made-up data, for a look around and for Google's reviewers.

**When the player is out of reach** it keeps following its rules by itself, also after a restart. Changes wait on the phone until the app next reaches the player. The phone only talks to the player while the app is open.

Without a paired phone, none of this runs (a volume limit set in Maintenance does, on its own).

Mustache OS Parent Controls goes out through Google Play (package `com.eviandalestudios.mustacheosparentcontrols`): raise `versionCode` in `parent/build.gradle.kts`, double-click `tools\play-build.cmd` and type the upload key's password, then run `node tools/play_upload.js`. Mustache OS itself stays off Play.

| Module | What it is |
|---|---|
| `app/` | Mustache OS, on the player |
| `parent/` | Mustache OS Parent Controls, on the phone |
| `link/` | What both share: the rules, the messages, the encrypted connection. Plain Kotlin, tested without Android |
| `tools/screens-test.py` | Home screen, volume limit, More apps and the light look on one emulator, at the size of a G7 and of a Tab A7 Lite |
| `tools/parent-test.py` | Runs both on two emulators; GitHub runs it for every pull request that touches them |

## Build / emulator / provision

The full day-of checklist for the real device is in **[INSTALL.md](INSTALL.md)**. Quick reference:

| Script | What it does |
|---|---|
| `.\tools\build.ps1 [gradle args]` | Build with Android Studio's bundled JDK; args go to gradlew verbatim (default `assembleDebug`) |
| `.\tools\provision.ps1` | Install + make device owner + HOME on the connected G7 (`-DryRunHide`, `-Emulator`, `-Unprovision`, `-Serial`, `-Apk`) |
| `.\tools\update.ps1` | Build with a rising versionCode and install over the existing app (`-Release`, `-NoBuild`, `-Serial`) |
| `.\tools\release.ps1` | Signed release APK + the QR-code payload for no-PC setup (see "QR-code setup") |
| `.\tools\run-all.ps1` | Emulator one-shot: SDK, AVD, boot, build, provision (`-WipeEmulator`, `-NoPause`) |
| `.\tools\watch.cmd` | Watches `tools\.trigger` for `build`, `diag` or `wipe` |
| `.\tools\diag.cmd` | Dumps device state to `tools\diag.log` |
| `.\tools\tablet.cmd` | Reach a player over Wi-Fi or USB: state, `logs`, `shot`, `report`, `install` (see "Troubleshooting from a PC") |

Emulator: `.\tools\run-all.ps1` (or `emulator-setup.ps1` + `emulator-run.ps1` + `provision.ps1 -Emulator`). Spotify does not install on the x86 emulator; use Maintenance > Main app > Musicolet to test. After the signing-key change the AVD must be wiped once (`-WipeEmulator`).

Real G7: follow INSTALL.md. Short version: set up without any account, enable USB debugging, `.\tools\provision.ps1 -DryRunHide`, then `.\tools\provision.ps1`, then finish setup on the device.

## Troubleshooting from a PC

`.\tools\tablet.cmd` finds the player on Wi-Fi or on the cable and shows its state. Add `logs` (`-Follow` to keep reading), `shot`, `report` (state, logs and a screenshot in `out\tablet\`), `install` or `off`.

Wi-Fi needs Android 11 or newer and two one-time approvals on the player, both only possible from Maintenance (so behind the PIN):

1. **This PC:** Maintenance > Allow PC connection, plug in the cable, tick "Always allow" and tap Allow. Without a cable, use `.\tools\tablet.cmd pair` instead.
2. **This Wi-Fi network:** Maintenance > Android settings > Developer options > Wireless debugging, tick "Always allow on this network" and tap Allow.

If the player isn't found by itself, run `.\tools\tablet.cmd connect <address:port>` with the "IP address & Port" from step 2's screen. The PC may be wired, as long as it's on the same home network. The port changes each time wireless debugging is turned on.

Android turns wireless debugging off when the player leaves Wi-Fi. Turn it back on in step 2's screen, or with the cable in and `.\tools\tablet.cmd wifi`. On a player you give away, turn Maintenance > Allow PC connection off.

## Older players and app versions

Some apps need a newer Android than cheap players ship with. That's a limit of the player, not of Mustache OS:

- **Yoto:** the current app needs Android 10. On an Android 9 player such as the G7, install **Yoto 3.32** or older from an APK site (see INSTALL.md, section 5b). The Play Store won't offer it.
- **Spotify:** the current app supports Android 7 and newer, so the OS isn't the problem. But some players come with an old Spotify that the player's maker preinstalled, which can't sign in, and the Play Store won't update it. Install the latest Spotify APK over it (INSTALL.md, section 5, step 4).

Mustache OS checks for both on the player. If it applies, the grown-ups Maintenance screen shows an "About this player" note once, and keeps it at the top of that screen afterwards. Newer players never see it.

## Battery

Cheap players have small batteries (the G7: 2000 mAh). Mustache OS keeps its own share near zero: no wake locks (except while an update downloads), and no background service unless a parent phone is paired or a volume limit is set (then a small one counts time, answers the phone and watches the volume). What it does to stretch the battery:

- Screen off after 1 minute (music keeps playing). Stays on while charging.
- Auto-brightness on players that have a light sensor.
- Location off unless you turn on **Find my player** in Maintenance (it's for Google Find My Device).

What helps most beyond that is in Spotify: download playlists so they play offline, then streaming over Wi-Fi isn't needed. Wi-Fi streaming and screen-on time are what drain these players, and that limit is the hardware.

## Web installer (any computer with Chrome or Edge)

Open https://eviandalestudios.github.io/mustache-os/ in Chrome or Edge, plug the player in and click Install. Nothing to download. It has been tried on a Samsung Galaxy Tab A7 Lite so far. Code and notes: [web-installer/](web-installer/README.md).

## One-click PC setup (Windows)

Download `MustacheOS-Installer.zip` from the latest release, unzip it, plug the player in and double-click **Install Mustache OS.cmd**. It fetches Google's adb tools and the latest Mustache OS, then walks you through the rest. The player must be factory reset with no Google account and have USB debugging on (the G7 has it on from the factory).

## QR-code setup (no PC, in testing)

1. Factory reset the player. On the very first welcome screen, **tap the same spot 6 times**.
2. Connect to Wi-Fi when asked. Android 9 downloads a QR reader first.
3. Scan the Mustache OS QR code. The player downloads Mustache OS and finishes setup as a locked player.
4. Tap the top-right corner 5 times fast to set your grown-ups PIN, then follow INSTALL.md section 5 to sign in to Spotify.

Not every player's setup screen supports the 6-tap QR mode. If nothing happens, use the one-click PC setup above. QR setup skips two PC-only tweaks: turning system animations off and pushing the nav bar off-screen.

Maintainers: `.\tools\release.ps1` builds the release APK and prints the QR payload. Upload `out\MustacheOS.apk` and `out\MustacheOS-Installer.zip` to a GitHub release; the QR always points at the latest release.

## Updating a player

Maintenance > **Update Mustache OS** checks the latest GitHub release and installs it over Wi-Fi. No PC needed, and the PIN, settings and apps stay. Mustache OS never checks by itself.

Android only accepts an update signed with the key the player was set up with. A player set up with another key says so and can only be updated from that key's PC (`.\tools\update.ps1`). Players on 0.2.1 or older don't have the button yet and need one last update over USB.

## Signing key

This repo ships no signing key. Make your own once, before you provision a device, and back it up: a device owner can only be updated by an APK signed with the same key, and losing it means a factory reset to ever update the device.

```powershell
keytool -genkeypair -keystore keystore\mustacheos.jks -alias mustacheos -keyalg RSA -keysize 4096 -validity 10000
```

Then put the passwords in `%USERPROFILE%\.gradle\gradle.properties` (not in the project):

```
MOS_STORE_PASSWORD=...
MOS_KEY_PASSWORD=...
```

Without a key the build falls back to Android's throwaway debug key and warns you.

Un-provision: Maintenance > *Uninstall Mustache OS*, or factory reset.
