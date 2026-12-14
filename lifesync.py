"""LifeSync: a small, private, content-addressed backup server."""
import argparse
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import secrets
import sqlite3
import ssl
import tempfile
from contextlib import closing
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, quote, urlsplit

VERSION = "0.1.0"
CHUNK = 1024 * 1024
MAX_SIZE = 512 * CHUNK

PAGE = """<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>LifeSync</title>
<style>*{box-sizing:border-box}body{background:#101820;color:#e6f1f1;font:16px system-ui,sans-serif;margin:0}main{max-width:760px;margin:auto;padding:32px 20px}h1{font-size:36px;letter-spacing:-1px;margin:0}p{color:#afc4c8}section{background:#192830;border:1px solid #30444c;border-radius:14px;padding:20px;margin:18px 0}input,button{font:inherit;padding:12px;border-radius:8px;border:1px solid #435962;background:#101820;color:#e6f1f1;max-width:100%}button{background:#a4ebd4;color:#12272a;font-weight:650;cursor:pointer}ul{padding:0;list-style:none}li{padding:10px 0;border-bottom:1px solid #30444c;display:flex;gap:12px;align-items:center;justify-content:space-between}li span{overflow-wrap:anywhere}#status{white-space:pre-wrap;overflow-wrap:anywhere}</style></head>
<body><main><h1>LifeSync</h1><p>Your old phone. Your private backup.</p>
<section><label for="token">Access key shown on the server</label><p><input id="token" type="password" autocomplete="off" placeholder="Access key"> <button id="connect">Connect</button></p></section>
<section><h2>Back up files</h2><input id="files" type="file" multiple><p><button id="upload">Upload selected files</button></p><p id="status" role="status"></p></section>
<section><h2>Stored files</h2><ul id="list"></ul></section></main>
<script>
const el=id=>document.getElementById(id);
let key="";
async function api(path,options={}){const r=await fetch(path,{...options,headers:{...options.headers,Authorization:"Bearer "+key},cache:"no-store"});if(!r.ok)throw Error("Request failed: "+r.status);return r}
const status=msg=>el("status").textContent=msg;
async function refresh(){const files=await (await api("/api/files")).json();const list=el("list");list.replaceChildren();for(const f of files){const li=document.createElement("li"),name=document.createElement("span"),btn=document.createElement("button");name.textContent=f.name+" ("+f.size.toLocaleString()+" bytes)";btn.textContent="Download";btn.onclick=async()=>{try{const blob=await (await api("/api/files/"+f.id)).blob();const url=URL.createObjectURL(blob);const a=document.createElement("a");a.href=url;a.download=f.name;a.click();setTimeout(()=>URL.revokeObjectURL(url),60000)}catch(e){status(e.message)}};li.append(name,btn);list.append(li)}}
el("connect").onclick=async()=>{key=el("token").value.trim();try{await refresh();status("Connected.")}catch(e){status(e.message)}};
el("upload").onclick=async()=>{const b=el("upload");b.disabled=true;let done=0;const files=Array.from(el("files").files);try{for(const f of files){status("Backing up "+f.name+"…");const r=await (await api("/api/files?name="+encodeURIComponent(f.name),{method:"POST",body:f})).json();done++;status(r.duplicate?"Already backed up.":"Saved.")}await refresh();status(done+" of "+files.length+" files processed.")}catch(e){status(e.message+"; "+done+" files processed.")}finally{b.disabled=false}};
</script></body></html>"""

class Vault:
    def __init__(self, root):
        self.root = Path(root).expanduser().resolve()
        self.root.mkdir(mode=0o700, parents=True, exist_ok=True)
        self.objects = self.root / "objects"
        self.objects.mkdir(mode=0o700, exist_ok=True)
        self.db = self.root / "index.sqlite3"
        with closing(self.connect()) as db, db:
            db.execute("""CREATE TABLE IF NOT EXISTS files(
                id INTEGER PRIMARY KEY, name TEXT NOT NULL, digest TEXT NOT NULL,
                size INTEGER NOT NULL, UNIQUE(name,digest))""")

    def connect(self):
        return sqlite3.connect(self.db, timeout=20)

    def list(self):
        with closing(self.connect()) as db:
            return [dict(id=i, name=n, size=s) for i,n,s in
                    db.execute("SELECT id,name,size FROM files ORDER BY id DESC")]

    def get(self, file_id):
        with closing(self.connect()) as db:
            return db.execute("SELECT name,digest,size FROM files WHERE id=?", (file_id,)).fetchone()

    def put(self, name, stream, size):
        digest = hashlib.sha256()
        path = None
        try:
            with tempfile.NamedTemporaryFile(dir=self.objects, delete=False) as out:
                path = Path(out.name)
                remaining = size
                while remaining:
                    data = stream.read(min(CHUNK, remaining))
                    if not data:
                        raise ValueError("Incomplete upload")
                    out.write(data)
                    digest.update(data)
                    remaining -= len(data)
                out.flush()
                os.fsync(out.fileno())
            key = digest.hexdigest()
            target = self.objects / key
            with closing(self.connect()) as db, db:
                db.execute("BEGIN IMMEDIATE")
                if not target.exists():
                    os.replace(path, target)
                else:
                    if target.stat().st_size != size:
                        raise OSError("Stored object size mismatch")
                cur = db.execute("INSERT OR IGNORE INTO files(name,digest,size) VALUES(?,?,?)",
                                 (name, key, size))
                duplicate = cur.rowcount == 0
                file_id = db.execute("SELECT id FROM files WHERE name=? AND digest=?",
                                     (name, key)).fetchone()[0]
            return {"id": file_id, "duplicate": duplicate, "sha256": key}
        finally:
            if path is not None:
                path.unlink(missing_ok=True)


class Server(ThreadingHTTPServer):
    daemon_threads = True
    def __init__(self, address, vault, token, max_size=MAX_SIZE):
        self.vault, self.token, self.max_size = vault, token, max_size
        super().__init__(address, Handler)

class Handler(BaseHTTPRequestHandler):
    def setup(self):
        super().setup()
        self.connection.settimeout(30)

    def log_message(self, fmt, *args):
        # Never log keys, names, or request URLs.
        pass

    def headers_for(self, code, mime, length, extra=None):
        self.send_response(code)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(length))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("X-Frame-Options", "DENY")
        if extra:
            for k,v in extra.items():
                self.send_header(k,v)
        self.end_headers()

    def json(self, code, value):
        data = json.dumps(value, ensure_ascii=False).encode()
        self.headers_for(code, "application/json; charset=utf-8", len(data))
        self.wfile.write(data)

    def authorized(self):
        provided = self.headers.get("Authorization", "").encode("utf-8")
        if not hmac.compare_digest(provided, ("Bearer "+self.server.token).encode()):
            self.json(401, {"error":"Access key required"})
            return False
        return True

    def do_GET(self):
        path = urlsplit(self.path).path
        if path == "/":
            data = PAGE.encode()
            self.headers_for(200, "text/html; charset=utf-8", len(data), {
                "Content-Security-Policy": "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'"
            })
            self.wfile.write(data)
            return
        if not self.authorized():
            return
        if path == "/api/files":
            self.json(200, self.server.vault.list())
            return
        match = re.fullmatch(r"/api/files/([0-9]{1,18})", path)
        record = self.server.vault.get(int(match[1])) if match else None
        if not record:
            self.json(404, {"error":"Not found"})
            return
        name, digest, size = record
        try:
            file = (self.server.vault.objects / digest).open("rb")
        except OSError:
            self.json(500, {"error":"Stored object unavailable"})
            return
        with file:
            self.headers_for(200, "application/octet-stream", size,
                             {"Content-Disposition": "attachment; filename*=UTF-8''"+quote(name,safe="")})
            while data := file.read(CHUNK):
                self.wfile.write(data)

    def do_POST(self):
        if not self.authorized():
            return
        url = urlsplit(self.path)
        if url.path != "/api/files":
            self.json(404, {"error":"Not found"})
            return
        name = parse_qs(url.query).get("name", [""])[0]
        if not name or len(name.encode()) > 255 or name in (".","..") or any(
                c in name for c in "/\\") or any(ord(c)<32 or ord(c)==127 for c in name):
            self.json(400, {"error":"Invalid filename"})
            return
        try:
            raw = self.headers.get("Content-Length", "")
            if not raw.isascii() or not raw.isdecimal() or self.headers.get("Transfer-Encoding"):
                raise ValueError()
            size = int(raw)
        except ValueError:
            self.json(411, {"error":"Valid Content-Length required"})
            return
        if size > self.server.max_size:
            self.json(413, {"error":"File too large"})
            return
        try:
            result = self.server.vault.put(name,self.rfile,size)
        except (OSError, ValueError, sqlite3.Error):
            self.json(500, {"error":"Upload failed"})
            return
        self.json(200 if result["duplicate"] else 201, result)

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--host", default="127.0.0.1", choices=["127.0.0.1","0.0.0.0"])
    p.add_argument("--port", type=int, default=8765)
    p.add_argument("--data", default="~/.lifesync")
    p.add_argument("--cert")
    p.add_argument("--key")
    p.add_argument("--allow-insecure-lan", action="store_true")
    args = p.parse_args()
    if bool(args.cert) != bool(args.key):
        p.error("--cert and --key must be used together")
    if args.host == "0.0.0.0" and not args.cert and not args.allow_insecure_lan:
        p.error("LAN requires TLS or explicit --allow-insecure-lan (trusted test networks only)")
    os.umask(0o077)
    token = secrets.token_urlsafe(32)
    with Server((args.host,args.port), Vault(args.data), token) as server:
        if args.cert:
            context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            context.load_cert_chain(args.cert,args.key)
            server.socket = context.wrap_socket(server.socket,server_side=True)
        print(f"LifeSync {VERSION} listening on {'https' if args.cert else 'http'}://{args.host}:{server.server_port}", flush=True)
        print(f"Access key (changes on restart): {token}", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass

if __name__ == "__main__":
    main()
