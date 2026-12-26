// End-to-end check against a simulated tablet (fake-usb.js). Not part of `npm test`:
// it needs Playwright with Chromium installed (`npm i -g playwright`), and `npm run build` first.
//   node test/e2e/run.mjs
import { spawn } from "node:child_process";
import { createRequire } from "node:module";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const { chromium, devices } = createRequire(import.meta.url)("playwright");
const port = 8766;
const server = spawn(process.execPath, [join(here, "../../serve.mjs")], { env: { ...process.env, PORT: String(port) }, stdio: "ignore" });
let failed = false;
const check = (ok, what) => { console.log(`${ok ? "ok  " : "FAIL"} ${what}`); if (!ok) failed = true; };
try {
    await new Promise((r) => setTimeout(r, 800));
    const browser = await chromium.launch();

    // 1. A fresh tablet goes all the way through.
    let page = await browser.newPage();
    await page.addInitScript({ path: join(here, "fake-usb.js") });
    await page.goto(`http://localhost:${port}/`);
    await page.click("#install");
    await page.waitForFunction(() => !document.getElementById("done").hidden || document.querySelector("#log .fail"), null, { timeout: 60000 });
    const fake = await page.evaluate(() => ({ shells: window.__fake.shells, pushed: window.__fake.pushed }));
    check(await page.locator("#done").isVisible(), "fresh tablet reaches the Done screen");
    check(fake.pushed > 1000000, `APK copied (${fake.pushed} bytes)`);
    check(fake.shells.includes("dpm set-device-owner com.uskali.spotkiosk/.AdminReceiver"), "device owner set");
    const stored = await page.evaluate(async () => (await indexedDB.databases()).map((d) => d.name));
    check(stored.length === 0, `no connection key is left in the browser (${stored.join(", ") || "nothing stored"})`);
    await page.close();

    // 2. A tablet that never answers the permission question times out with a way forward.
    page = await browser.newPage();
    await page.clock.install();
    await page.addInitScript({ path: join(here, "fake-usb.js") });
    await page.addInitScript(() => window.addEventListener("DOMContentLoaded", () => { window.__fake.authDelay = 1e9; }));
    await page.goto(`http://localhost:${port}/`);
    await page.click("#install");
    await page.clock.runFor(5000);
    await page.clock.runFor(100000);
    await page.waitForSelector("#log .fail", { timeout: 5000 });
    check((await page.locator("#log .fail").innerText()).includes("off and on again"), "silent tablet: clear message");
    check(await page.locator("#install").isEnabled(), "silent tablet: Try again is available");
    await page.close();

    // 3. From an Android phone: the phone's own steps, a cable test that changes nothing, then an install.
    const phone = await browser.newContext({ ...devices["Pixel 7"] });
    page = await phone.newPage();
    await page.addInitScript({ path: join(here, "fake-usb.js") });
    await page.goto(`http://localhost:${port}/`);
    check(await page.getByText("Cable the two together").isVisible(), "phone: cable steps are shown");
    check(!(await page.getByText("Plug the player into this computer").isVisible()), "phone: computer step is hidden");
    check(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), "phone: nothing runs off the side");
    if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT, fullPage: true });
    await page.click("#check");
    await page.locator("#log").getByText("ready for Mustache OS").waitFor({ timeout: 10000 });
    const looked = await page.evaluate(() => ({ shells: window.__fake.shells, pushed: window.__fake.pushed }));
    check(looked.pushed === 0 && !looked.shells.some((c) => /^(pm install|dpm|settings put|rm|am)/.test(c)), "phone: cable test changes nothing");
    await page.waitForFunction(() => !document.getElementById("install").disabled);
    await page.click("#install");
    await page.waitForFunction(() => !document.getElementById("done").hidden || document.querySelector("#log .fail"), null, { timeout: 60000 });
    check(await page.locator("#done").isVisible(), "phone: install reaches the Done screen after a cable test");
    for (const [flag, words] of [["noDevice", "This device"], ["refuseOpen", "tap OK"]]) {
        await page.waitForFunction(() => !document.getElementById("install").disabled);
        await page.evaluate((f) => { window.__fake.noDevice = window.__fake.refuseOpen = false; window.__fake[f] = true; }, flag);
        await page.click("#install");
        await page.waitForSelector("#log .fail", { timeout: 5000 });
        check((await page.locator("#log .fail").innerText()).includes(words), `phone: ${flag} says what to do`);
    }
    await phone.close();

    // 4. A phone in "desktop site" mode looks like a computer, and can switch.
    page = await browser.newPage();
    await page.addInitScript({ path: join(here, "fake-usb.js") });
    await page.goto(`http://localhost:${port}/`);
    check(!(await page.getByText("Cable the two together").isVisible()), "computer: phone steps are hidden");
    await page.getByRole("button", { name: "Show the phone steps" }).click();
    check(await page.getByText("Cable the two together").isVisible(), "computer: can switch to the phone steps");
    await browser.close();
} finally {
    server.kill();
}
process.exit(failed ? 1 : 0);
