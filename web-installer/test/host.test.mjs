import assert from "node:assert/strict";
import { test } from "node:test";
import { hostKind, messagesFor } from "../src/host.js";

test("tells a phone from a computer", () => {
    assert.equal(hostKind({ userAgent: "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 Chrome/140.0.0.0 Mobile Safari/537.36" }), "phone");
    assert.equal(hostKind({ userAgent: "", userAgentData: { platform: "Android" } }), "phone");
    assert.equal(hostKind({ userAgent: "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/140.0.0.0", userAgentData: { platform: "Windows" } }), "computer");
    assert.equal(hostKind({ userAgent: "Mozilla/5.0 (X11; CrOS x86_64 14541.0.0) Chrome/140.0.0.0" }), "computer");
});

test("both kinds have the same messages", () => {
    assert.deepEqual(Object.keys(messagesFor("phone")), Object.keys(messagesFor("computer")));
});
