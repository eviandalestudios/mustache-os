// Browser side of the Mustache OS web installer: talks to the player over WebUSB
// (Chrome, Edge and other Chromium browsers) and runs the steps in provision.js.

import { Adb, AdbDaemonTransport } from "@yume-chan/adb";
import AdbWebCredentialStore from "@yume-chan/adb-credential-web";
import { AdbDaemonWebUsbDevice, AdbDaemonWebUsbDeviceManager } from "@yume-chan/adb-daemon-webusb";
import { ReadableStream } from "@yume-chan/stream-extra";
import { provision, SetupError } from "./provision.js";

const APK_URL = "MustacheOS.apk";
const CHUNK = 64 * 1024;

const $ = (id) => document.getElementById(id);
const log = $("log");
const button = $("install");
const details = $("details");

function line(cls, text) {
    const li = document.createElement("li");
    li.className = cls;
    li.textContent = text;
    log.appendChild(li);
    li.scrollIntoView({ block: "nearest" });
    return li;
}

let progressLine = null;
const ui = {
    step(title) { progressLine = null; line("step", title); },
    ok(text) { progressLine = null; line("ok", text); },
    warn(text) { line("warn", text); },
    progress(fraction) {
        const text = `${Math.round(fraction * 100)}%`;
        if (progressLine) progressLine.textContent = text;
        else progressLine = line("progress", text);
    },
};

function fail(message, detail) {
    line("fail", message);
    if (detail) {
        details.hidden = false;
        $("details-text").textContent = detail;
    }
    button.disabled = false;
    button.textContent = "Try again";
}

async function fetchApk() {
    const response = await fetch(APK_URL, { cache: "no-cache" });
    if (!response.ok) throw new SetupError("Could not download Mustache OS. Check your internet connection and try again.", `HTTP ${response.status}`);
    return new Uint8Array(await response.arrayBuffer());
}

function wrap(adb) {
    return {
        shell: (cmd) => adb.subprocess.noneProtocol.spawnWaitText(cmd),
        async push(path, bytes, onProgress) {
            let offset = 0;
            const file = new ReadableStream({
                pull(controller) {
                    if (offset >= bytes.length) { controller.close(); return; }
                    const end = Math.min(offset + CHUNK, bytes.length);
                    controller.enqueue(bytes.subarray(offset, end));
                    offset = end;
                    onProgress(offset / bytes.length);
                },
            });
            const sync = await adb.sync();
            try {
                await sync.write({ filename: path, file, permission: 0o644 });
            } finally {
                await sync.dispose();
            }
        },
    };
}

async function run() {
    button.disabled = true;
    log.replaceChildren();
    details.hidden = true;
    $("done").hidden = true;

    const manager = AdbDaemonWebUsbDeviceManager.BROWSER;
    let adb;
    try {
        ui.step("Finding the player");
        const usb = await manager.requestDevice();
        if (!usb) {
            fail("No player was chosen. Plug it in, make sure USB debugging is on, and pick it from the list. If the list is empty, try another cable: some only charge.");
            return;
        }
        ui.ok(usb.name || usb.serial);

        let connection;
        try {
            connection = await usb.connect();
        } catch (e) {
            if (e instanceof AdbDaemonWebUsbDevice.DeviceBusyError) {
                throw new SetupError(
                    "Another program on this computer is already talking to the player. Close Android Studio and any phone tools, then try again. If you use adb, run 'adb kill-server' first.",
                    String(e),
                );
            }
            throw e;
        }

        ui.step("Asking the player for permission");
        const waiting = line("warn", "Look at the player: tick 'Always allow from this computer' and tap Allow.");
        const transport = await AdbDaemonTransport.authenticate({
            serial: usb.serial,
            connection,
            credentialStore: new AdbWebCredentialStore("Mustache OS installer"),
        });
        waiting.remove();
        adb = new Adb(transport);
        ui.ok("Connected.");

        ui.step("Downloading Mustache OS");
        const apk = await fetchApk();
        ui.ok(`${(apk.length / 1048576).toFixed(1)} MB`);

        await provision(wrap(adb), apk, ui);

        $("done").hidden = false;
        $("done").scrollIntoView({ block: "nearest" });
        button.textContent = "Set up another player";
        button.disabled = false;
    } catch (e) {
        if (e instanceof SetupError) fail(e.message, e.detail);
        else fail("Setup stopped unexpectedly. Unplug the player, plug it back in and try again.", String(e && e.stack ? e.stack : e));
    } finally {
        try { await adb?.close(); } catch { /* already gone */ }
    }
}

if (!AdbDaemonWebUsbDeviceManager.BROWSER) {
    $("unsupported").hidden = false;
    button.disabled = true;
} else {
    button.addEventListener("click", run);
}

fetch("version.json", { cache: "no-cache" })
    .then((r) => (r.ok ? r.json() : null))
    .then((v) => { if (v && v.version) $("version").textContent = `Installs Mustache OS ${v.version}.`; })
    .catch(() => {});
