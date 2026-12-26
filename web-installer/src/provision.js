// Mustache OS provisioning steps, shared by the web installer.
// Mirrors tools/provision.ps1. Kept free of browser and USB code so it can be tested
// with a fake device: everything goes through `device.shell(command)` and `device.push(...)`.

export const PKG = "com.uskali.spotkiosk";
export const ADMIN = `${PKG}/.AdminReceiver`;
export const HOME_ACTIVITY = `${PKG}/.KioskActivity`;
export const SPOTIFY = "com.spotify.music";
export const REMOTE_APK = "/data/local/tmp/mustacheos.apk";
export const MIN_API = 28;

/** An error whose message is written for the grown-up doing the install. */
export class SetupError extends Error {
    constructor(message, detail = "") {
        super(message);
        this.name = "SetupError";
        this.detail = detail;
    }
}

const shellOf = (device) => async (cmd) => (await device.shell(cmd)).replace(/\r/g, "");

/** Owner lines from `dumpsys device_policy` (works on Android 9, unlike `dpm list-owners`). */
export function parseOwners(dumpsys) {
    // Case-sensitive on purpose: ordinary device admins print 'testOnlyAdmin=' lines.
    return dumpsys
        .split("\n")
        .filter((l) => /^\s*(Device Owner|Profile Owner|admin=ComponentInfo)/.test(l))
        .map((l) => l.trim());
}

export function countUsers(pmListUsers) {
    return pmListUsers.split("\n").filter((l) => /UserInfo\{/.test(l)).length;
}

export function countAccounts(dumpsysAccount) {
    return dumpsysAccount.split("\n").filter((l) => /Account \{/.test(l)).length;
}

export function explainInstallFailure(out) {
    if (/UPDATE_INCOMPATIBLE|signatures do not match|INCONSISTENT_CERTIFICATES/.test(out)) {
        return "This player already has a copy of Mustache OS signed with a different key. Factory reset the player, then run the installer again.";
    }
    if (/USER_RESTRICTED/.test(out)) {
        return "The player is refusing installs over USB. In Developer options, turn on 'Install via USB' if it is there and accept any question on the player's screen. If Mustache OS is already set up, turn on 'Allow PC connection' and 'Install or update apps' in the grown-ups screen first.";
    }
    if (/VERSION_DOWNGRADE/.test(out)) {
        return "The player already has a newer Mustache OS than this installer carries. Nothing to do.";
    }
    if (/INSUFFICIENT_STORAGE/.test(out)) {
        return "The player does not have enough free storage.";
    }
    return "The player refused the install. The technical details below say why.";
}

/**
 * Looks at the player and says whether Mustache OS can go on it. Changes nothing.
 * @returns { model, release, api, alreadyOwner }
 */
export async function inspect(device, ui) {
    const sh = shellOf(device);
    ui.step("Checking the player");
    const model = (await sh("getprop ro.product.model")).trim();
    const release = (await sh("getprop ro.build.version.release")).trim();
    const apiStr = (await sh("getprop ro.build.version.sdk")).trim();
    if (!/^\d+$/.test(apiStr)) {
        throw new SetupError("Could not read the player's Android version. Unlock its screen and try again.", apiStr);
    }
    const api = Number(apiStr);
    ui.ok(`${model || "Player"}, Android ${release}`);
    if (api < MIN_API) {
        throw new SetupError(`This player runs Android ${release}. Mustache OS needs Android 9 or newer.`);
    }

    const owners = parseOwners(await sh("dumpsys device_policy"));
    const alreadyOwner = owners.some((l) => l.includes(PKG));
    if (!alreadyOwner && owners.length > 0) {
        throw new SetupError(
            "Another app already manages this player, and only one can. Factory reset the player and skip signing in during setup.",
            owners.join("\n"),
        );
    }

    if (alreadyOwner) {
        ui.ok("Mustache OS is already set up here.");
    } else {
        const users = countUsers(await sh("pm list users"));
        if (users !== 1) {
            throw new SetupError(
                `The player has ${users} users. Mustache OS can only be set up with one. Remove guest users, extra users and work profiles in Settings, or factory reset the player.`,
            );
        }
        const accounts = countAccounts(await sh("dumpsys account"));
        if (accounts !== 0) {
            throw new SetupError(
                `The player has ${accounts} account${accounts === 1 ? "" : "s"} signed in. Mustache OS can only be set up with none. In Settings > Accounts, remove every account (Google and Samsung or other maker accounts), then try again. You sign in to Google again after setup.`,
            );
        }
        ui.ok("One user and no accounts.");
    }
    return { model, release, api, alreadyOwner };
}

/**
 * Runs the whole setup.
 * @param device  { shell(cmd): Promise<string>, push(path, bytes, onProgress): Promise<void> }
 * @param apk     Uint8Array with the Mustache OS APK
 * @param ui      { step(title), ok(text), warn(text), progress(fraction) }
 * @returns       { model, release, api, alreadyOwner }
 */
export async function provision(device, apk, ui) {
    const sh = shellOf(device);

    const { model, release, api, alreadyOwner } = await inspect(device, ui);

    ui.step("Copying Mustache OS to the player");
    await device.push(REMOTE_APK, apk, (f) => ui.progress(f));
    ui.ok("Copied.");

    ui.step("Installing");
    const installOut = await sh(`pm install -r -t ${REMOTE_APK}`);
    await sh(`rm -f ${REMOTE_APK}`);
    if (!/Success/.test(installOut)) {
        throw new SetupError(explainInstallFailure(installOut), installOut.trim());
    }
    ui.ok("Installed.");

    ui.step("Locking the player down");
    if (!alreadyOwner) {
        const out = await sh(`dpm set-device-owner ${ADMIN}`);
        if (!/Success/.test(out)) {
            const hint = /accounts|users/i.test(out)
                ? "Android still sees an extra user or account. Check Settings > Accounts and Settings > Users, or factory reset the player and skip signing in."
                : "Android refused to put Mustache OS in charge of this player.";
            throw new SetupError(hint, out.trim());
        }
    }
    await sh(`cmd package set-home-activity ${HOME_ACTIVITY}`);
    await sh("am start -a android.intent.action.MAIN -c android.intent.category.HOME");
    ui.ok("Mustache OS is the home screen.");

    // Best effort from here on: none of these stop the player from working.
    await sh(`dumpsys deviceidle whitelist +${SPOTIFY}`);
    await sh(`cmd appops set ${SPOTIFY} RUN_ANY_IN_BACKGROUND allow`);
    for (const k of ["window_animation_scale", "transition_animation_scale", "animator_duration_scale"]) {
        await sh(`settings put global ${k} 0`);
    }
    // `wm overscan` only exists up to Android 10. It hides the on-screen buttons of players like the G7.
    if (api < 30) {
        const density = (await sh("wm density")).replace(/[^0-9]/g, "");
        const px = /^\d+$/.test(density) ? Math.round((48 * Number(density)) / 160) : 72;
        await sh(`wm overscan 0,0,0,-${px}`);
    }

    ui.step("Checking");
    const after = parseOwners(await sh("dumpsys device_policy"));
    if (!after.some((l) => l.includes(PKG))) {
        throw new SetupError("Setup finished but Mustache OS is not in charge of the player. Run the installer again.", after.join("\n"));
    }
    ui.ok("Mustache OS is in charge of the player.");

    return { model, release, api, alreadyOwner };
}
