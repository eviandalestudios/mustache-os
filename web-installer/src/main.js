// Browser side of the Mustache OS web installer: talks to the player over WebUSB
// (Chrome, Edge and other Chromium browsers) and runs the steps in provision.js.

import { Adb, AdbDaemonTransport } from "@yume-chan/adb";
import { AdbDaemonWebUsbDevice, AdbDaemonWebUsbDeviceManager } from "@yume-chan/adb-daemon-webusb";
import { ReadableStream } from "@yume-chan/stream-extra";
import { provision, SetupError } from "./provision.js";

const APK_URL = "MustacheOS.apk";

// The key this page shows the player lives only while the page is open, and never touches the
// browser's storage. A stored key would stay usable by this web address long after setup, on every
// player that was told "Always allow".
let pageKey = null;
const credentialStore = {
    async generateKey() {
        const { privateKey } = await crypto.subtle.generateKey(
            { name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-1" },
            true, ["sign", "verify"],
        );
        pageKey = { buffer: new Uint8Array(await crypto.subtle.exportKey("pkcs8", privateKey)), name: `MustacheOS@${location.hostname}` };
        return pageKey;
    },
    *iterateKeys() {
        if (pageKey) yield pageKey;
    },
};
// Earlier versions of this page did store one. Throw it away.
try { indexedDB.deleteDatabase("Tango"); } catch { /* no storage in this browser */ }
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

// Everything the installer does is also kept as plain text, so a stall can be reported.
const trace = [];
function note(text) {
    trace.push(`${new Date().toISOString().slice(11, 19)} ${text}`);
    $("details-text").textContent = trace.join("\n");
}

/** Rejects with a SetupError if `promise` takes longer than `seconds`. */
function within(promise, seconds, message) {
    let timer;
    const timeout = new Promise((_, reject) => {
        timer = setTimeout(() => reject(new SetupError(message, `Timed out after ${seconds} s`)), seconds * 1000);
    });
    return Promise.race([promise, timeout]).finally(() => clearTimeout(timer));
}

let progressLine = null;
const ui = {
    step(title) { progressLine = null; note(`== ${title}`); line("step", title); },
    ok(text) { progressLine = null; note(`ok: ${text}`); line("ok", text); },
    warn(text) { note(`warn: ${text}`); line("warn", text); },
    progress(fraction) {
        const text = `${Math.round(fraction * 100)}%`;
        if (progressLine) progressLine.textContent = text;
        else progressLine = line("progress", text);
    },
};

function fail(message, detail) {
    line("fail", message);
    note(`STOPPED: ${message}`);
    if (detail) note(detail);
    button.disabled = false;
    button.textContent = "Try again";
}

/** Logs the first raw USB transfers, so a player that never answers can be told apart from one never asked. */
function traceUsb(raw) {
    if (raw.__traced) return;
    raw.__traced = true;
    let budget = 40;
    const hex = (view) => Array.from(new Uint8Array(view.buffer, view.byteOffset, Math.min(view.byteLength, 24)), (b) => b.toString(16).padStart(2, "0")).join("");
    const shape = () => (raw.configuration?.interfaces ?? []).map((i) => {
        const a = i.alternate;
        return `if${i.interfaceNumber}${i.claimed ? "*" : ""} ${a.interfaceClass}/${a.interfaceSubclass}/${a.interfaceProtocol} ${a.endpoints.map((e) => `${e.direction}${e.endpointNumber}:${e.type}:${e.packetSize}`).join(",")}`;
    }).join(" | ");
    for (const name of ["open", "selectConfiguration", "claimInterface", "selectAlternateInterface", "releaseInterface", "reset", "close", "clearHalt"]) {
        const original = raw[name].bind(raw);
        raw[name] = async (...args) => {
            try {
                const result = await original(...args);
                note(`usb ${name}(${args.join(",")}) ok`);
                if (name === "claimInterface") note(`usb shape: ${shape()}`);
                return result;
            } catch (e) {
                note(`usb ${name}(${args.join(",")}) FAILED ${e}`);
                throw e;
            }
        };
    }
    const transferOut = raw.transferOut.bind(raw);
    raw.transferOut = async (endpoint, data) => {
        const log = budget-- > 0;
        try {
            const r = await transferOut(endpoint, data);
            if (log) note(`usb out ep${endpoint} ${data.byteLength}b -> ${r.status} ${r.bytesWritten}b ${data.byteLength <= 24 ? hex(ArrayBuffer.isView(data) ? data : new Uint8Array(data)) : ""}`);
            return r;
        } catch (e) {
            note(`usb out ep${endpoint} ${data.byteLength}b FAILED ${e}`);
            throw e;
        }
    };
    const transferIn = raw.transferIn.bind(raw);
    raw.transferIn = async (endpoint, length) => {
        const log = budget-- > 0;
        if (log) note(`usb in ep${endpoint} ask ${length}b`);
        try {
            const r = await transferIn(endpoint, length);
            if (log) note(`usb in ep${endpoint} -> ${r.status} ${r.data?.byteLength ?? 0}b ${r.data ? hex(r.data) : ""}`);
            return r;
        } catch (e) {
            note(`usb in ep${endpoint} FAILED ${e}`);
            throw e;
        }
    };
}

async function fetchApk() {
    const response = await fetch(APK_URL, { cache: "no-cache" });
    if (!response.ok) throw new SetupError("Could not download Mustache OS. Check your internet connection and try again.", `HTTP ${response.status}`);
    return new Uint8Array(await response.arrayBuffer());
}

function wrap(adb) {
    return {
        async shell(cmd) {
            note(`$ ${cmd}`);
            const seconds = cmd.startsWith("pm install") ? 300 : 60;
            const out = await within(
                adb.subprocess.noneProtocol.spawnWaitText(cmd),
                seconds,
                "The player stopped answering. Unplug it, plug it back in and try again.",
            );
            const text = out.trim();
            if (text) note(text.length > 1500 ? `${text.slice(0, 1500)}\n[... ${text.length - 1500} more characters]` : text);
            return out;
        },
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
    trace.length = 0;
    details.hidden = false;
    $("done").hidden = true;
    note(navigator.userAgent);

    const manager = AdbDaemonWebUsbDeviceManager.BROWSER;
    let adb;
    let usb;
    let unplugged;
    const onDisconnect = (event) => {
        note(`USB disconnect: ${event.device?.productName ?? "unknown device"}`);
        if (usb && event.device === usb.raw) unplugged?.();
    };
    navigator.usb.addEventListener("disconnect", onDisconnect);
    // Rejects when the player drops off USB. Samsung tablets do this once when their USB mode changes.
    const stayedPlugged = new Promise((_, reject) => {
        unplugged = () => reject(new SetupError(
            "The player disconnected from USB. Tablets often do this once, right after you answer a question on their screen. Leave the cable in, wait a few seconds and click Try again.",
        ));
    });
    stayedPlugged.catch(() => {});
    try {
        ui.step("Finding the player");
        usb = await manager.requestDevice();
        if (!usb) {
            fail("No player was chosen. Plug it in, make sure USB debugging is on, and pick it from the list. If the list is empty, try another cable: some only charge.");
            return;
        }
        ui.ok(usb.name || usb.serial);
        note(`USB ${usb.raw.vendorId.toString(16)}:${usb.raw.productId.toString(16)} serial ${usb.serial}`);

        traceUsb(usb.raw);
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
        const waiting = line("warn", "Look at the player. If it asks 'Allow USB debugging?', tap Allow. There is no need to tick 'Always allow'. (A question about access to the tablet's data is a different one and does not count.)");
        const transport = await within(
            Promise.race([
                AdbDaemonTransport.authenticate({
                    serial: usb.serial,
                    connection,
                    credentialStore,
                }),
                stayedPlugged,
            ]),
            90,
            "The player never asked 'Allow USB debugging?', or nobody answered it. On the player, open Settings > Developer options, turn USB debugging off and on again, keep the screen unlocked, then click Try again. If you did tap Allow, click Try again and tap Allow once more.",
        );
        waiting.remove();
        note(`banner: ${JSON.stringify(transport.banner)}`);
        adb = new Adb(transport);
        ui.ok("Connected.");

        ui.step("Downloading Mustache OS");
        const apk = await fetchApk();
        ui.ok(`${(apk.length / 1048576).toFixed(1)} MB`);

        await Promise.race([provision(wrap(adb), apk, ui), stayedPlugged]);

        $("done").hidden = false;
        $("done").scrollIntoView({ block: "nearest" });
        button.textContent = "Set up another player";
        button.disabled = false;
    } catch (e) {
        if (e instanceof SetupError) fail(e.message, e.detail);
        else fail("Setup stopped unexpectedly. Unplug the player, plug it back in and try again.", String(e && e.stack ? e.stack : e));
    } finally {
        navigator.usb.removeEventListener("disconnect", onDisconnect);
        // Let go of the player so "Try again" can open it. Never wait on a dead connection.
        const letGo = (async () => {
            try { await adb?.close(); } catch { /* already gone */ }
            try { await usb?.raw.close(); } catch { /* already gone */ }
        })();
        await Promise.race([letGo, new Promise((r) => setTimeout(r, 3000))]);
    }
}

$("copy").addEventListener("click", async () => {
    await navigator.clipboard.writeText(trace.join("\n"));
    $("copy").textContent = "Copied";
    setTimeout(() => { $("copy").textContent = "Copy"; }, 1500);
});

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
