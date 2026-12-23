#!/usr/bin/env node
// Uploads Mustache OS Parent Controls to Google Play's internal testing track.
//
// Usage: node tools/play_upload.js draft|completed "What's new"
//   draft      saves the release in Play Console without sending it to testers (default)
//   completed  sends it to the internal testers
// Ask Eric before every upload. The app must already exist in Play Console, and the uploader's
// service account needs permission for it there. Its key file stays outside this project:
// PLAY_UPLOADER_KEY, or EviandaleStudiosSigning\play-uploader-key.json in the home folder.
// Build first: gradlew :parent:bundleRelease with PLAY_UPLOAD_KEYSTORE and PLAY_UPLOAD_PASSWORD set.
const fs = require("fs"), os = require("os"), path = require("path"), crypto = require("crypto");

const PACKAGE = "com.eviandalestudios.mustacheosparentcontrols";
const BUNDLE = path.join(__dirname, "..", "parent", "build", "outputs", "bundle", "release", "parent-release.aab");
const KEY = process.env.PLAY_UPLOADER_KEY || path.join(os.homedir(), "EviandaleStudiosSigning", "play-uploader-key.json");
const API = "https://androidpublisher.googleapis.com";
const APP = `/androidpublisher/v3/applications/${PACKAGE}/edits`;

const [status = "draft", notes = ""] = process.argv.slice(2);
if (!["draft", "completed"].includes(status)) { console.error("First argument: draft or completed"); process.exit(1); }

async function token() {
  const key = JSON.parse(fs.readFileSync(KEY, "utf8"));
  const part = (o) => Buffer.from(JSON.stringify(o)).toString("base64url");
  const now = Math.floor(Date.now() / 1000);
  const claim = part({ alg: "RS256", typ: "JWT" }) + "." + part({
    iss: key.client_email, scope: "https://www.googleapis.com/auth/androidpublisher",
    aud: "https://oauth2.googleapis.com/token", iat: now, exp: now + 3600,
  });
  const signature = crypto.sign("RSA-SHA256", Buffer.from(claim), key.private_key).toString("base64url");
  const r = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion: claim + "." + signature }),
  });
  if (!r.ok) throw new Error(`Sign-in failed: ${r.status} ${await r.text()}`);
  return (await r.json()).access_token;
}

(async () => {
  const auth = { Authorization: "Bearer " + await token() };
  const call = async (method, url, body, type = "application/json") => {
    const r = await fetch(API + url, { method, headers: { ...auth, "Content-Type": type }, body });
    if (!r.ok) throw new Error(`${method} ${url}: ${r.status} ${await r.text()}`);
    return r.json();
  };
  const edit = (await call("POST", APP, "{}")).id;
  const { versionCode } = await call("POST", `/upload${APP}/${edit}/bundles?uploadType=media`,
    fs.readFileSync(BUNDLE), "application/octet-stream");
  const release = { versionCodes: [String(versionCode)], status };
  if (notes) release.releaseNotes = [{ language: "en-US", text: notes }];
  await call("PUT", `${APP}/${edit}/tracks/internal`, JSON.stringify({ track: "internal", releases: [release] }));
  await call("POST", `${APP}/${edit}:commit`, "");
  console.log(`Version code ${versionCode} is on internal testing (${status}).`);
})().catch((e) => { console.error(e.message); process.exit(1); });
