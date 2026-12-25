// Builds the web installer into web-installer/dist: index.html, installer.js,
// MustacheOS.apk and version.json. Upload that folder to any HTTPS host.
//
//   node build.mjs                      bundle, and download the latest release APK from GitHub
//   node build.mjs --apk path\to.apk    bundle with a local APK (version read from ..\VERSION)
//   node build.mjs --no-apk             bundle only (the page will fail at the download step)
//
// A downloaded release must be signed with the Mustache OS key, or the build stops: the page must
// never hand out an APK from anyone else. A fork that publishes its own builds sets
// MOS_SIGNING_CERT_SHA256 to its own key's certificate fingerprint.
//
// The APK must sit next to the page: browsers refuse to read GitHub's release
// downloads from another site (no cross-origin headers).

import { build } from "esbuild";
import { copyFile, mkdir, readFile, writeFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { signingCertSha256 } from "./apk-cert.mjs";

const here = dirname(fileURLToPath(import.meta.url));
const dist = join(here, "dist");
const args = process.argv.slice(2);
const apkArg = args.includes("--apk") ? args[args.indexOf("--apk") + 1] : null;
const REPO = "eviandalestudios/mustache-os";
const SIGNED_BY = (process.env.MOS_SIGNING_CERT_SHA256 || "f0b56082643e742e5101d933247fb5177706cb0282a870a8db90940efa45142a")
    .replace(/[^0-9a-f]/gi, "").toLowerCase();

await mkdir(dist, { recursive: true });
await build({
    entryPoints: [join(here, "src/main.js")],
    outfile: join(dist, "installer.js"),
    bundle: true,
    format: "esm",
    target: "chrome100",
    minify: true,
    legalComments: "linked",
});
await copyFile(join(here, "src/index.html"), join(dist, "index.html"));

let version = null;
if (args.includes("--no-apk")) {
    console.log("Skipped the APK (--no-apk).");
} else if (apkArg) {
    await copyFile(apkArg, join(dist, "MustacheOS.apk"));
    version = (await readFile(join(here, "../VERSION"), "utf8")).trim();
    // Your own file, for trying things out: say who signed it, but go on.
    const signer = signingCertSha256(await readFile(apkArg));
    if (signer !== SIGNED_BY) console.warn(`Note: this APK is not signed with the release key (signed by ${signer || "nobody"}). Fine for a test, not for the public page.`);
} else {
    const latest = await fetch(`https://github.com/${REPO}/releases/latest`, { redirect: "manual" });
    const tag = (latest.headers.get("location") || "").split("/tag/")[1];
    if (!tag) throw new Error("Could not find the latest release tag on GitHub.");
    const res = await fetch(`https://github.com/${REPO}/releases/download/${tag}/MustacheOS.apk`);
    if (!res.ok) throw new Error(`APK download failed: HTTP ${res.status}`);
    const apk = new Uint8Array(await res.arrayBuffer());
    const signer = signingCertSha256(apk);
    if (signer !== SIGNED_BY) throw new Error(`The APK of release ${tag} is not signed with the Mustache OS key (signed by ${signer || "nobody"}). Not building the page with it.`);
    await writeFile(join(dist, "MustacheOS.apk"), apk);
    version = tag.replace(/^v/, "");
}
if (version) await writeFile(join(dist, "version.json"), JSON.stringify({ version }) + "\n");
console.log(`Built ${dist}${version ? ` with Mustache OS ${version}` : ""}`);
