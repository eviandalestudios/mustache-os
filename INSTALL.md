# MustacheOS install checklist (HiFi Walker G7)

Follow this top to bottom. All commands are Windows PowerShell 5.1, run from the project root (`SpotKiosk\`). Package: `com.uskali.spotkiosk`.

**What the G7 actually is (verified 2026-10-22):** MediaTek white-label board, **Android 9 / API 28**, arm64-v8a, 2 GB / 16 GB, build `T04_55_2_16_4inch_M406_ST7701S_sh1282G003_V1.0_20240701`. Play Store and GMS are present. Spotify 8.7.18 (2022) is preloaded by the vendor and is too old to sign in. USB debugging is **on from the factory**; tapping Build number opens a factory-test screen instead of unlocking Developer options. No power menu is needed: hold power ~10 s to turn it off.

## 0. Before you start

1. **Back up `keystore\mustacheos.jks`** (and its passwords) somewhere off this PC. Every update must be signed with this exact key. **If you lose it, the only way to ever update the G7 is a factory reset.**
2. Build once to prove the toolchain works:

   ```powershell
   .\tools\build.ps1
   ```

   Expected: `Running: gradlew.bat "assembleDebug"`, then `BUILD SUCCESSFUL`.

## 1. PC prerequisites

1. Android SDK Platform-Tools installed (Android Studio > Settings > Languages & Frameworks > Android SDK > SDK Tools). The scripts find `adb.exe` under `%LOCALAPPDATA%\Android\Sdk\platform-tools`.
2. A **data** USB cable, straight into the PC. No driver was needed for the G7.

## 2. Device prep

1. Power on the G7 and go through setup **without adding any account**. Wi-Fi is fine.
2. Plug in the cable. ADB is already enabled on this ROM; if a "Allow USB debugging?" prompt appears, accept it with **Always allow**.
3. Check the PC sees it:

   ```powershell
   $adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
   & $adb devices
   ```

   Expected: `0123456789ABCDEF  device`.

## 3. Look at what the kiosk will hide

```powershell
.\tools\provision.ps1 -DryRunHide
```

Read-only. The G7 ships with streaming-service bloat (Kindle, Tidal, Deezer, Facebook, …) and nothing worth keeping. Hiding is reversible.

## 4. Provision

```powershell
.\tools\provision.ps1
```

Success looks like: `Model: G7 / Android: 9 / API: 28` with a yellow API-28 note, `(no device or profile owner)`, `[ok] Exactly one user.`, `[ok] Zero accounts.`, `[ok] Installed.`, `[ok] Device owner set.`, `[ok] System animations off.`, `[ok] Nav bar pushed off-screen`, `[ok] MustacheOS is device owner.`, and the G7 shows the MustacheOS home screen. Safe to re-run.

## 5. First run on the device

1. Enter Maintenance: **tap the top-right corner 5 times fast**, or **long-press the status line**. Set the 6-digit PIN and write it down.
2. Turn on **Install or update apps** (auto-expires after 30 minutes).
3. Open **Settings** from Maintenance and add a Google account. **It must be an adult account** (your own, or one made just for this player). A Family Link–supervised child account cannot be added: Family Link needs to become profile owner, MustacheOS is already device owner, and the sign-in loops forever on "Setting up supervision". If you got stuck in that loop: Home, then Settings > Accounts > remove the half-added account, and Settings > Security > Device admin apps > untick Family Link if present.
4. **Replace the preloaded Spotify** (Play Store won't update it). On the PC download the newest non-beta Spotify APK from https://www.apkmirror.com/apk/spotify-ltd/spotify/ (the *universal* nodpi APK is fine; must be a plain APK, not a bundle) into `Downloads\` with a name starting `spotify`, then double-click `tools\spotify-update.cmd`. It installs over the preload (falls back to uninstall + install on a signature mismatch) and prints `versionName=9.x`.
5. Open Spotify from the tile and sign in with the listener's **Spotify** account (independent of the Google account).
6. In Spotify's settings, for a low-end board: Data Saver on, Canvas off, Crossfade 0, Autoplay off, streaming quality Normal, friend activity off.
7. Back in Maintenance, turn **"Install or update apps" OFF**.

### 5b. Yoto (optional second app)

MustacheOS shows a **Yoto** tile next to **My songs** whenever `com.yotoplay.yoto` is installed, and lets it run inside the kiosk.

1. The Play Store won't install it: Yoto 3.33+ needs Android 10. **Yoto 3.32** (minSdk 26) works on the G7 and is installed (2026-12-13).
2. Download a 3.32 `.xapk` into `Downloads\` with `yoto` in the name. Use the one whose `manifest.json` lists `config.arm64_v8a` (`com.yotoplay.yoto_3.32.xapk`, ~32 MB); the ~35 MB APKPure copy is 32-bit only.
3. Maintenance: **Allow PC connection** ON and **Install or update apps** ON. Double-click `tools\yoto-update.cmd`. It unzips the XAPK, installs base + arm64 + density/language splits with `adb install-multiple`, prints `versionName=3.32` and opens Yoto.
4. Sign in to Yoto, then turn **"Install or update apps" OFF**. Play won't update it; it stays on 3.32 until Yoto's servers stop accepting that version.

## 6. Lockdown checks

From the locked, normal state:

- [ ] Home button returns to MustacheOS / Spotify, never to a launcher or other app.
- [ ] Back cannot escape the allowed app.
- [ ] Recents does nothing.
- [ ] The notification shade pulls down and shows the music controls, but nothing else: no quick settings (Wi-Fi, Bluetooth, the gear).
- [ ] Long-press power shows **nothing** (no menu at all; the G7's menu had a Screenshot entry).
- [ ] Volume key popup appears, but its gear button does nothing.
- [ ] Swiping near the bottom edge does not bring up the nav bar.
- [ ] Home-screen Wi-Fi / Bluetooth buttons open the Mustache OS Wi-Fi and Bluetooth pages; Back, Done and Home all return to the kiosk, never to the Android Settings menu.
- [ ] Wi-Fi page lists nearby networks and joins one with a password.
- [ ] Start a playlist, screen off, leave it **15 minutes**. Audio keeps playing.
- [ ] Bluetooth headphones pair from the Bluetooth page and audio survives screen-off.
- [ ] "More options" on either page asks for the PIN before opening Android's own settings.
- [ ] **Reboot**. It must come back straight into the locked kiosk.

If anything fails, capture state with `.\tools\diag.cmd` (writes `tools\diag.log`).

## 7. Updates (any time USB debugging is on)

```powershell
.\tools\update.ps1
```

Builds with a fresh versionCode, installs in place, and the new versionCode makes the kiosk re-apply policy. Add `-Release` for a release build.

## 8. Write down the G7 recovery-mode key combo

Do this **before** step 9. Usually hold **Power + Volume Up** from fully off. Write it on paper and keep it with the device.

## 9. Disable USB debugging

On the G7: Maintenance > **Allow PC connection** (turn it OFF). Confirm. (adb stops working until you re-enable it from Maintenance.)

## 10. Day-2 updates

1. On the G7: Maintenance > **Allow PC connection** (turn it ON).
2. On the PC: `.\tools\update.ps1`.
3. Disable USB debugging again (step 9).

## 11. Recovery

- **Forgot the PIN:** with a paired parent phone, set a new one in Mustache OS Parent Controls: Maintenance > **New PIN**. Without one there is no way around it, with or without a PC. (`adb shell pm clear` does not reset it: Android refuses to clear the data of the app that is in charge of the device.) The way back is recovery mode (step 8) and a factory reset. FRP will ask for the Google account that was on the device. Then start again from step 2. So keep the PIN written down next to the recovery key combo.
- **Un-provision on purpose:** Maintenance > **Uninstall Mustache OS**.
- **Nav bar back:** `& $adb shell wm overscan reset`.
- **"Signature mismatch" / `INSTALL_FAILED_UPDATE_INCOMPATIBLE`** on MustacheOS: wrong keystore. A device-owner app cannot be uninstalled, so the fix on the G7 is a factory reset.
- **`INSTALL_FAILED_VERSION_DOWNGRADE`:** use `.\tools\update.ps1`, which always stamps a higher versionCode.

## 12. Things that are NOT fixable without root / reflashing

- The two "HiFi Walker" boot screens (bootloader `logo.bin` and `/system/media/bootanimation.zip`). MustacheOS takes over the moment Android is up.

## 13. Script notes (why the tools look the way they do)

- `build.ps1` hands the quoted args to `cmd.exe` because PowerShell 5.1 splatting into `gradlew.bat` produced `Task 's' is ambiguous`.
- `device.ps1` starts the adb server with `Start-Process -PassThru` + `WaitForExit()` — piping `adb start-server` hangs PowerShell when the daemon forks, and `Start-Process -Wait` hangs too (it waits for the forked daemon).
- `sdk.ps1` names the emulator path `$EmulatorExe` because `provision.ps1` has a `[switch]$Emulator` and dot-sourcing clobbered it.
- `provision.ps1` reads owners from `dumpsys device_policy` (`dpm list-owners` is Android 10+) with a **case-sensitive** match (`-match` also hits `testOnlyAdmin=`).
- `minSdk` is 28; `setUserControlDisabledPackages` and `setLocationEnabled` (API 30) are guarded and skipped on the G7.
- `com.android.settings` is only on the lock-task allow-list while the kiosk itself opens it; otherwise the volume-popup gear was an exit into Settings.
- `LOCK_TASK_FEATURE_GLOBAL_ACTIONS` is off (power menu had a Screenshot entry).

## 14. Emulator notes

- The AVD must be **wiped once** after the signing-key change: `.\tools\run-all.ps1 -WipeEmulator`.
- Spotify cannot install on the x86 emulator. Use Maintenance > **Main app** > **Musicolet**.
- `.\tools\provision.ps1 -Emulator` targets a running emulator.
