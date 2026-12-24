// Reads who signed an APK: the SHA-256 of its signing certificate, from the APK Signing Block
// (signature scheme v2 or v3, which every Mustache OS build has). Android itself checks that the
// signature fits the file when it installs; this only answers "signed with which key?".
import { createHash } from "node:crypto";

const V2 = 0x7109871a;
const V3 = 0xf05368c0;
const MAGIC = "APK Sig Block 42";

/** @param {Uint8Array} apk @returns {string|null} lowercase hex, or null if the APK has no v2/v3 signature */
export function signingCertSha256(apk) {
    const buf = Buffer.from(apk.buffer, apk.byteOffset, apk.byteLength);
    // End of central directory: 22 bytes plus a comment of at most 65535.
    let eocd = -1;
    for (let i = buf.length - 22; i >= Math.max(0, buf.length - 22 - 65535); i--) {
        if (buf.readUInt32LE(i) === 0x06054b50) { eocd = i; break; }
    }
    if (eocd < 0) return null;
    const directory = buf.readUInt32LE(eocd + 16);
    if (directory < 32 || directory > buf.length) return null;
    if (buf.toString("latin1", directory - 16, directory) !== MAGIC) return null;
    const size = Number(buf.readBigUInt64LE(directory - 24));
    const start = directory - size - 8;
    if (start < 0 || Number(buf.readBigUInt64LE(start)) !== size) return null;

    const certs = {};
    let at = start + 8;
    const end = directory - 24;
    while (at + 12 <= end) {
        const length = Number(buf.readBigUInt64LE(at));
        const id = buf.readUInt32LE(at + 8);
        if (length < 4 || at + 8 + length > end) return null;
        if (id === V2 || id === V3) certs[id] = firstCertificate(buf.subarray(at + 12, at + 8 + length));
        at += 8 + length;
    }
    const cert = certs[V3] || certs[V2];
    return cert ? createHash("sha256").update(cert).digest("hex") : null;
}

/** signers > first signer > signed data > (digests, certificates > first certificate) */
function firstCertificate(block) {
    try {
        const signers = prefixed(block, 0).value;
        const signer = prefixed(signers, 0).value;
        const signed = prefixed(signer, 0).value;
        const digests = prefixed(signed, 0);
        const certificates = prefixed(signed, digests.next).value;
        return prefixed(certificates, 0).value;
    } catch {
        return null;
    }
}

function prefixed(buf, at) {
    const length = buf.readUInt32LE(at);
    if (at + 4 + length > buf.length) throw new RangeError("cut short");
    return { value: buf.subarray(at + 4, at + 4 + length), next: at + 4 + length };
}
