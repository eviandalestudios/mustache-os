// npm test   Runs the provisioning steps against a fake player.
import assert from "node:assert/strict";
import { test } from "node:test";
import { ADMIN, PKG, SetupError, countAccounts, countUsers, inspect, parseOwners, provision } from "../src/provision.js";

const quiet = { step() {}, ok() {}, warn() {}, progress() {} };
const OWNED = `  Device Owner: \n    admin=ComponentInfo{${PKG}/${PKG}.AdminReceiver}\n`;

function fakePlayer(over = {}) {
    const state = { api: "34", owner: "", users: 1, accounts: 0, install: "Success\n", dpm: `Success: Device owner set to package ${ADMIN}\n`, ...over };
    const calls = [];
    let pushed = 0;
    return {
        calls,
        get pushed() { return pushed; },
        async shell(cmd) {
            calls.push(cmd);
            if (cmd === "getprop ro.product.model") return "SM-T220\r\n";
            if (cmd === "getprop ro.build.version.release") return "14\r\n";
            if (cmd === "getprop ro.build.version.sdk") return state.api + "\r\n";
            if (cmd === "dumpsys device_policy") return state.owner;
            if (cmd === "pm list users") return "Users:\n" + "\tUserInfo{0:Owner:c13} running\n".repeat(state.users);
            if (cmd === "dumpsys account") return "Accounts: " + state.accounts + "\n" + "  Account {name=a@b.c, type=com.google}\n".repeat(state.accounts);
            if (cmd.startsWith("pm install")) return state.install;
            if (cmd.startsWith("dpm set-device-owner")) { if (/Success/.test(state.dpm)) state.owner = OWNED; return state.dpm; }
            if (cmd === "wm density") return "Physical density: 240\n";
            return "";
        },
        async push(path, bytes, onProgress) { pushed = bytes.length; onProgress(1); },
    };
}

test("parsers", () => {
    assert.equal(parseOwners(OWNED + "  testOnlyAdmin=false\n").length, 2);
    assert.equal(parseOwners("Current Device Policy Manager state:\n  Enabled Device Admins (User 0):\n").length, 0);
    assert.equal(countUsers("Users:\n\tUserInfo{0:Owner:c13} running\n\tUserInfo{10:Guest:404}\n"), 2);
    assert.equal(countAccounts("Accounts: 1\n  Account {name=a@b.c, type=com.google}\n"), 1);
});

test("fresh player: installs, sets owner, sets home", async () => {
    const p = fakePlayer();
    const r = await provision(p, new Uint8Array(10), quiet);
    assert.deepEqual(r, { model: "SM-T220", release: "14", api: 34, alreadyOwner: false });
    assert.equal(p.pushed, 10);
    assert.ok(p.calls.includes(`dpm set-device-owner ${ADMIN}`));
    assert.ok(p.calls.includes(`cmd package set-home-activity ${PKG}/.KioskActivity`));
    assert.ok(!p.calls.some((c) => c.startsWith("wm overscan")), "no overscan on Android 11+");
    assert.ok(p.calls.indexOf("pm install -r -t /data/local/tmp/mustacheos.apk") < p.calls.indexOf(`dpm set-device-owner ${ADMIN}`));
});

test("inspect only looks: nothing copied, installed or changed", async () => {
    for (const over of [{}, { owner: OWNED, accounts: 2 }]) {
        const p = fakePlayer(over);
        const r = await inspect(p, quiet);
        assert.equal(r.alreadyOwner, Boolean(over.owner));
        assert.equal(p.pushed, 0);
        assert.ok(p.calls.every((c) => /^(getprop|dumpsys (device_policy|account)$|pm list users$)/.test(c)), p.calls.join("; "));
    }
});

test("Android 9 player gets the nav bar pushed off-screen", async () => {
    const p = fakePlayer({ api: "28" });
    await provision(p, new Uint8Array(1), quiet);
    assert.ok(p.calls.includes("wm overscan 0,0,0,-72"));
});

test("already provisioned: updates without touching the owner", async () => {
    const p = fakePlayer({ owner: OWNED, accounts: 2 });
    const r = await provision(p, new Uint8Array(1), quiet);
    assert.equal(r.alreadyOwner, true);
    assert.ok(!p.calls.some((c) => c.startsWith("dpm set-device-owner")));
});

for (const [name, over, pattern] of [
    ["too old", { api: "27" }, /Android 9 or newer/],
    ["account present", { accounts: 1 }, /1 account signed in/],
    ["two users", { users: 2 }, /2 users/],
    ["other owner", { owner: "  Device Owner: \n    admin=ComponentInfo{com.other/.Admin}\n" }, /Another app already manages/],
    ["wrong key", { install: "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: signatures do not match]" }, /different key/],
    ["dpm refuses", { dpm: "java.lang.IllegalStateException: Not allowed to set the device owner because there are already some accounts on the device" }, /extra user or account/],
]) {
    test(`stops with a clear message: ${name}`, async () => {
        const p = fakePlayer(over);
        await assert.rejects(provision(p, new Uint8Array(1), quiet), (e) => e instanceof SetupError && pattern.test(e.message));
        if (name !== "dpm refuses" && name !== "wrong key") assert.equal(p.pushed, 0, "nothing copied before the checks pass");
    });
}
