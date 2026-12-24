// npm test   Reads the signer out of APKs put together here, byte by byte.
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { test } from "node:test";
import { signingCertSha256 } from "../apk-cert.mjs";

const V2 = 0x7109871a, V3 = 0xf05368c0;
const u32 = (n) => { const b = Buffer.alloc(4); b.writeUInt32LE(n); return b; };
const u64 = (n) => { const b = Buffer.alloc(8); b.writeBigUInt64LE(BigInt(n)); return b; };
const prefixed = (...parts) => { const body = Buffer.concat(parts); return Buffer.concat([u32(body.length), body]); };
const sha = (b) => createHash("sha256").update(b).digest("hex");

/** One signature scheme's entry: signers > signer > signed data > (digests, certificates). */
function scheme(id, cert) {
    const signed = prefixed(prefixed(Buffer.from("digests")), prefixed(prefixed(cert), prefixed(Buffer.from("a second certificate"))));
    const value = prefixed(prefixed(signed, prefixed(Buffer.from("signatures")), prefixed(Buffer.from("public key"))));
    return Buffer.concat([u64(4 + value.length), u32(id), value]);
}

function apk(entries, comment = "") {
    const files = Buffer.from("the zip's files would be here");
    const pairs = Buffer.concat(entries);
    const size = pairs.length + 8 + 16;
    const block = entries.length ? Buffer.concat([u64(size), pairs, u64(size), Buffer.from("APK Sig Block 42")]) : Buffer.alloc(0);
    const directory = Buffer.from("central directory");
    const eocd = Buffer.alloc(22 + comment.length);
    eocd.writeUInt32LE(0x06054b50, 0);
    eocd.writeUInt32LE(directory.length, 12);
    eocd.writeUInt32LE(files.length + block.length, 16);
    eocd.writeUInt16LE(comment.length, 20);
    eocd.write(comment, 22, "latin1");
    return new Uint8Array(Buffer.concat([files, block, directory, eocd]));
}

const mine = Buffer.from("my certificate"), theirs = Buffer.from("somebody else's");

test("reads the first certificate of a v2 signature", () => {
    assert.equal(signingCertSha256(apk([scheme(V2, mine)])), sha(mine));
});

test("prefers v3, like Android does, and skips entries it doesn't know", () => {
    const padding = Buffer.concat([u64(4 + 5), u32(0x42726577), Buffer.alloc(5)]);
    assert.equal(signingCertSha256(apk([padding, scheme(V2, theirs), scheme(V3, mine)])), sha(mine));
});

test("finds the end of the zip behind a comment", () => {
    assert.equal(signingCertSha256(apk([scheme(V2, mine)], "a comment at the end")), sha(mine));
});

test("another signer reads as another signer", () => {
    assert.notEqual(signingCertSha256(apk([scheme(V2, theirs)])), sha(mine));
});

test("no signature, a plain file or a cut-off file is nobody", () => {
    assert.equal(signingCertSha256(apk([])), null);
    assert.equal(signingCertSha256(new Uint8Array(Buffer.from("not a zip at all"))), null);
    assert.equal(signingCertSha256(new Uint8Array(0)), null);
    const whole = apk([scheme(V2, mine)]);
    assert.equal(signingCertSha256(whole.subarray(0, whole.length - 30)), null);
    const broken = Buffer.from(whole);
    broken.writeUInt32LE(0xffffff, Buffer.from(whole).indexOf("my certificate") - 4); // a certificate longer than the file
    assert.equal(signingCertSha256(new Uint8Array(broken)), null);
});
