# Mustache OS web installer

A single web page that sets up a player over USB, straight from Chrome or Edge. It does what
`tools\provision.ps1` does (install the APK, make Mustache OS the device owner and home screen),
with nothing to download. It works wherever the browser has WebUSB: Windows, Mac, Chromebook, Linux
and Android phones (with a USB-C cable to the player). Firefox and Safari do not have WebUSB.

**Status: early.** It has set up one real device, a Samsung Galaxy Tab A7 Lite, from Chrome on
Windows (2026-12-22). The setup steps are also tested against a fake player (`npm test`) and the page
runs end to end against a simulated tablet (`node test/e2e/run.mjs`, needs Playwright).

## Try it on your computer

Needs [Node.js](https://nodejs.org) 20 or newer.

```
cd web-installer
npm install
npm run build      # bundles the page and downloads the latest release APK into dist\
npm run serve      # http://localhost:8765
```

`node build.mjs --apk ..\out\MustacheOS.apk` bundles a local APK instead.

## Hosting

Upload `dist\` to any HTTPS host. `MustacheOS.apk` must be served from the same site as the page:
browsers refuse to read GitHub's release downloads from another site. The workflow in
`.github/workflows/web-installer.yml` publishes `dist\` to GitHub Pages and rebuilds it on every release.

## Things to know

- If the player never shows "Allow USB debugging?", turn USB debugging off and on again in its
  Developer options. A Galaxy Tab A7 Lite needed this after an earlier attempt was left unanswered.

- If another program on the computer is already talking to the player (Android Studio, a running
  `adb` server), the browser cannot open it. Close it or run `adb kill-server`.
- The player must be factory reset with no accounts, and have USB debugging on. That is an Android
  rule for setting a device owner over USB, the same as for the PowerShell installer.
- `wm overscan` (hiding the on-screen buttons) only runs on Android 10 and older; Android 11 removed it.
- Built on [Tango / ya-webadb](https://github.com/yume-chan/ya-webadb) (MIT).
