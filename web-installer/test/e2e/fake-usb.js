// A simulated tablet: replaces navigator.usb with a fake adb daemon so the real page and the real
// adb library can be run end to end without hardware. Used by run.mjs. window.__fake holds its state.
(() => {
  const enc = new TextEncoder(), dec = new TextDecoder();
  const CMD = { CNXN: 0x4e584e43, AUTH: 0x48545541, OPEN: 0x4e45504f, OKAY: 0x59414b4f, WRTE: 0x45545257, CLSE: 0x45534c43 };
  const F = (window.__fake = { state: { api: "34", owner: "", accounts: 0 }, shells: [], pushed: 0, authDelay: 300 });
  const queue = []; let waiter = null;
  const emit = (chunk) => { if (waiter) { const w = waiter; waiter = null; w(chunk); } else queue.push(chunk); };
  function send(command, arg0, arg1, payload = new Uint8Array(0)) {
    (F.trace ||= []).push('> ' + String.fromCharCode(command&255,(command>>8)&255,(command>>16)&255,command>>>24) + ' ' + arg0 + ' ' + arg1);
    if (typeof payload === "string") payload = enc.encode(payload);
    const h = new DataView(new ArrayBuffer(24));
    h.setUint32(0, command, true); h.setUint32(4, arg0, true); h.setUint32(8, arg1, true);
    h.setUint32(12, payload.length, true); h.setUint32(16, 0, true); h.setUint32(20, (command ^ 0xffffffff) >>> 0, true);
    emit(new Uint8Array(h.buffer)); if (payload.length) emit(payload);
  }
  const OWNED = "  Device Owner: \n    admin=ComponentInfo{com.uskali.spotkiosk/com.uskali.spotkiosk.AdminReceiver}\n";
  function shell(cmd) {
    F.shells.push(cmd); const s = F.state;
    if (cmd === "getprop ro.product.model") return "SM-T220\n";
    if (cmd === "getprop ro.build.version.release") return "14\n";
    if (cmd === "getprop ro.build.version.sdk") return s.api + "\n";
    if (cmd === "dumpsys device_policy") return s.owner;
    if (cmd === "pm list users") return "Users:\n\tUserInfo{0:Owner:c13} running\n";
    if (cmd === "dumpsys account") return "Accounts: " + s.accounts + "\n" + "  Account {name=a, type=b}\n".repeat(s.accounts);
    if (cmd.startsWith("pm install")) return "Success\n";
    if (cmd.startsWith("dpm set-device-owner")) { s.owner = OWNED; return "Success: Device owner set\n"; }
    return "";
  }
  const socks = new Map(); let nextId = 100;
  function onSync(sock, data) {
    { const a = sock.buf || new Uint8Array(0); const n = new Uint8Array(a.length + data.length); n.set(a); n.set(data, a.length); sock.buf = n; }
    for (;;) {
      if (sock.buf.length < 8) return;
      const id = dec.decode(sock.buf.subarray(0, 4)); const len = new DataView(sock.buf.buffer, sock.buf.byteOffset + 4, 4).getUint32(0, true);
      const body = id === "DONE" || id === "QUIT" ? 0 : len;
      if (sock.buf.length < 8 + body) return;
      sock.buf = sock.buf.slice(8 + body);
      if (id === "DATA") F.pushed += len;
      else if (id === "DONE") { const r = new Uint8Array(8); r.set(enc.encode("OKAY")); send(CMD.WRTE, sock.remote, sock.local, r); }
      else if (id === "SEND") F.pushPath = "seen";
      else if (id === "QUIT") { send(CMD.CLSE, sock.remote, sock.local); return; }
      else { F.unknownSync = id; }
    }
  }
  let pendingHeader = null;
  function onPacket(h, payload) {
    const command = h.getUint32(0, true), arg0 = h.getUint32(4, true), arg1 = h.getUint32(8, true);
    (F.trace ||= []).push('< ' + String.fromCharCode(command&255,(command>>8)&255,(command>>16)&255,command>>>24) + ' ' + arg0 + ' ' + arg1 + ' ' + dec.decode(payload.subarray(0,40)));
    if (command === CMD.CNXN) send(CMD.AUTH, 1, 0, new Uint8Array(20));
    else if (command === CMD.AUTH) {
      if (arg0 === 3) setTimeout(() => send(CMD.CNXN, 0x01000001, 256 * 1024, "device::ro.product.name=x;ro.product.model=SM-T220;ro.product.device=x;features=" + (F.features || "")), F.authDelay);
      else send(CMD.AUTH, 1, 0, new Uint8Array(20));
    } else if (command === CMD.OPEN) {
      const service = dec.decode(payload).replace(/\0$/, ""); const remote = nextId++;
      const sock = { local: arg0, remote, service }; socks.set(remote, sock);
      send(CMD.OKAY, remote, arg0);
      if (/^(shell|exec):/.test(service)) { const out = shell(service.replace(/^(shell|exec):/, "")); if (out) { send(CMD.WRTE, remote, arg0, out); sock.closeOnAck = true; } else send(CMD.CLSE, remote, arg0); }
      else if (service !== "sync:") { F.unknownService = service; send(CMD.CLSE, remote, arg0); }
    } else if (command === CMD.WRTE) {
      const sock = socks.get(arg1); send(CMD.OKAY, arg1, arg0);
      if (sock && sock.service === "sync:") onSync(sock, payload);
    } else if (command === CMD.OKAY) { const sock = socks.get(arg1); if (sock && sock.closeOnAck) { sock.closeOnAck = false; send(CMD.CLSE, sock.remote, sock.local); }
    } else if (command === CMD.CLSE) { const sock = socks.get(arg1); if (sock) { socks.delete(arg1); } }
  }
  const alt = { interfaceClass: 255, interfaceSubclass: 66, interfaceProtocol: 1, endpoints: [
    { endpointNumber: 1, direction: "in", type: "bulk", packetSize: 512 }, { endpointNumber: 2, direction: "out", type: "bulk", packetSize: 512 } ] };
  const iface = { interfaceNumber: 0, alternate: alt, alternates: [alt], claimed: false };
  const config = { configurationValue: 1, interfaces: [iface] };
  const device = {
    serialNumber: "FAKE123", productName: "SM-T220", manufacturerName: "samsung", vendorId: 0x04e8, productId: 0x6860,
    opened: false, configuration: config, configurations: [config],
    async open() { if (F.refuseOpen) throw new DOMException("Access denied.", "SecurityError"); this.opened = true; }, async close() { this.opened = false; },
    async clearHalt() {}, async selectConfiguration() {}, async claimInterface() { iface.claimed = true; }, async releaseInterface() {}, async selectAlternateInterface() {}, async reset() {},
    async transferOut(ep, data) { try { return await this._out(ep, data); } catch (e) { F.err = String(e.stack); throw e; } },
    async _out(ep, data) {
      const u = data instanceof Uint8Array ? data : new Uint8Array(data.buffer || data);
      if (u.length === 0) return { status: 'ok', bytesWritten: 0 };
      if (!pendingHeader) { const h = new DataView(u.slice().buffer); if (h.getUint32(12, true) === 0) onPacket(h, new Uint8Array(0)); else pendingHeader = h; }
      else { const h = pendingHeader; pendingHeader = null; onPacket(h, u.slice()); }
      return { status: "ok", bytesWritten: u.length };
    },
    async transferIn() {
      const chunk = queue.length ? queue.shift() : await new Promise((r) => (waiter = r));
      await new Promise((r) => setTimeout(r, 1));
      return { status: "ok", data: new DataView(chunk.buffer, chunk.byteOffset, chunk.byteLength) };
    },
  };
  const usb = { requestDevice: async () => { if (F.noDevice) throw new DOMException("No device selected.", "NotFoundError"); return device; }, getDevices: async () => [device], addEventListener() {}, removeEventListener() {}, dispatchEvent() { return true; } };
  window.USBConnectionEvent = class extends Event { constructor(t, i) { super(t); this.device = i.device; } };
  Object.defineProperty(Navigator.prototype, "usb", { get: () => usb, configurable: true });
})();
