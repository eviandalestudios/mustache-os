// Serves web-installer/dist on http://localhost:8765 for trying the page on this computer.
// Browsers allow USB access on localhost without HTTPS.
import { createReadStream, existsSync, statSync } from "node:fs";
import { createServer } from "node:http";
import { dirname, extname, join, normalize } from "node:path";
import { fileURLToPath } from "node:url";

const dist = join(dirname(fileURLToPath(import.meta.url)), "dist");
const types = { ".html": "text/html; charset=utf-8", ".js": "text/javascript", ".json": "application/json", ".apk": "application/vnd.android.package-archive", ".txt": "text/plain" };
const port = Number(process.env.PORT) || 8765;

createServer((req, res) => {
    const path = normalize(decodeURIComponent(new URL(req.url, "http://x").pathname));
    const file = join(dist, path === "/" || path === "\\" ? "index.html" : path);
    if (!file.startsWith(dist) || !existsSync(file) || !statSync(file).isFile()) {
        res.writeHead(404).end("Not found");
        return;
    }
    res.writeHead(200, { "Content-Type": types[extname(file)] || "application/octet-stream", "Content-Length": statSync(file).size });
    createReadStream(file).pipe(res);
}).listen(port, "127.0.0.1", () => console.log(`Mustache OS web installer: http://localhost:${port}`));
