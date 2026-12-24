// End-to-end check against a simulated tablet (fake-usb.js). Not part of `npm test`:
// it needs Playwright with Chromium installed (`npm i -g playwright`), and `npm run build` first.
//   node test/e2e/run.mjs
import { spawn } from "node:child_process";
import { createRequire } from "node:module";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const { chromium } = createRequire(import.meta.url)("playwright");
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
    await browser.close();
} finally {
    server.kill();
}
process.exit(failed ? 1 : 0);
