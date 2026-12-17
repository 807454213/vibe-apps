"""WristLink LAN bridge. Private configuration and aggregate status live in LocalAppData."""
import argparse
import asyncio
import collections
import datetime as dt
import hmac
import ipaddress
import json
import os
from pathlib import Path
import secrets
import ssl
import subprocess
import time

from lan_discovery import LanAdapters, listen_on_lan

ROOT = Path(os.environ["LOCALAPPDATA"]) / "BandLinkGuard" / "lan"
HERE = Path(__file__).resolve().parent
PORT = 43871
PS = str(Path(os.environ["SystemRoot"]) / "System32/WindowsPowerShell/v1.0/powershell.exe")
CONFIG = ROOT / "server.json"
STATUS = ROOT / "status.json"


def provision(host, adb):
    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import ec
    from cryptography.x509.oid import NameOID
    if not ipaddress.IPv4Address(host).is_private:
        raise ValueError("A private LAN IPv4 address is required")
    if host not in {str(addr.ip) for addr in LanAdapters().addresses()}:
        raise ValueError("Use the active Wi-Fi or Ethernet address for initial pairing")
    ROOT.mkdir(parents=True, exist_ok=True)
    if not CONFIG.exists():
        key = ec.generate_private_key(ec.SECP256R1())
        name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "WristLink LAN")])
        now = dt.datetime.now(dt.timezone.utc)
        cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
                .serial_number(x509.random_serial_number()).not_valid_before(now - dt.timedelta(days=1))
                .not_valid_after(now + dt.timedelta(days=1825)).sign(key, hashes.SHA256()))
        (ROOT / "cert.pem").write_bytes(cert.public_bytes(serialization.Encoding.PEM))
        (ROOT / "key.pem").write_bytes(key.private_bytes(serialization.Encoding.PEM,
            serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
        cfg = {"token": secrets.token_hex(32), "pin": cert.fingerprint(hashes.SHA256()).hex()}
    else:
        cfg = json.loads(CONFIG.read_text())
    cfg.pop("adapter", None)
    cfg.update(host=host, port=PORT)
    tmp = CONFIG.with_suffix(".tmp")
    tmp.write_text(json.dumps(cfg))
    tmp.replace(CONFIG)
    # Provision on the already authorized USB channel. Secrets stay out of command arguments.
    result = subprocess.run([adb, "-d", "shell", "-T", "run-as cn.bandlink.guard sh -c "
                             "'mkdir -p files && cat > files/wrist-pair.tmp && chmod 600 files/wrist-pair.tmp && mv files/wrist-pair.tmp files/wrist-pair.json'"],
                            input=json.dumps(cfg).encode(), capture_output=True)
    if result.returncode:
        raise RuntimeError("USB pairing failed")
    print("Paired over USB.", flush=True)


class Bridge:
    def __init__(self, cfg):
        self.cfg = cfg
        self.sources = {}
        self.sources_version = 0
        self.filtered = 0
        self.queue = collections.deque(maxlen=100)
        self.client = None
        self.ready = False
        self.last_peer = None
        peer_file = ROOT / "last-peer.txt"
        if peer_file.exists():
            try:
                self.last_peer = str(ipaddress.IPv4Address(peer_file.read_text().strip()))
            except (OSError, ValueError):
                pass
        self.received = self.delivered = 0
        self.signal = asyncio.Event()

    def status(self):
        tmp = STATUS.with_suffix(".tmp")
        tmp.write_text(json.dumps(dict(pid=os.getpid(), watcher=self.ready, connected=self.client is not None,
                                       received=self.received, delivered=self.delivered, filtered=self.filtered, time=int(time.time()))))
        try:
            os.replace(tmp, STATUS)
        except PermissionError:
            pass

    async def watch(self):
        while True:
            proc = await asyncio.create_subprocess_exec(PS, "-NoProfile", "-ExecutionPolicy", "RemoteSigned", "-STA",
                "-File", str(HERE / "Watch-WindowsToast.ps1"), "-BridgePid", str(os.getpid()), stdout=asyncio.subprocess.PIPE,
                stderr=subprocess.DEVNULL, creationflags=subprocess.CREATE_NO_WINDOW)
            try:
                async for raw in proc.stdout:
                    if raw.strip() == b"READY":
                        self.ready = True
                    else:
                        data = json.loads(raw)
                        app_id = data.get("appId") or "unknown"
                        name = data.get("appName") or app_id
                        if self.sources.get(app_id) != name:
                            self.sources[app_id] = name
                            self.sources_version += 1
                        if data.get("type") != "source":
                            self.queue.append((time.monotonic(), data))
                            self.received += 1
                        self.signal.set()
                    self.status()
            except (ValueError, UnicodeError):
                pass
            finally:
                if proc.returncode is None:
                    proc.kill()
                await proc.wait()
                self.ready = False
                self.status()
            await asyncio.sleep(4)

    async def serve(self, reader, writer):
        try:
            auth = await asyncio.wait_for(reader.readline(), 6)
            credential, _, version = auth.strip().partition(b" ")
            use_rules = version == b"apps1"
            if not hmac.compare_digest(credential, self.cfg["token"].encode()):
                return
            peer = writer.get_extra_info("peername")[0]
            if peer != self.last_peer:
                self.last_peer = peer
                try:
                    (ROOT / "last-peer.txt").write_text(peer)
                except OSError:
                    pass
            old = self.client
            self.client = writer
            if old is not None:
                old.close()
            self.status()
            writer.write(b"OK\n")
            await writer.drain()
            sent_sources = -1
            while self.client is writer:
                if use_rules and sent_sources != self.sources_version:
                    sent_sources = self.sources_version
                    catalog = {"type": "sources", "apps": self.sources}
                    writer.write(json.dumps(catalog).encode() + b"\n")
                    await writer.drain()
                while self.queue and time.monotonic() - self.queue[0][0] > 120:
                    self.queue.popleft()
                if self.queue:
                    _, notice = self.queue[0]
                    mode = "full"
                    if use_rules:
                        offer = {"type": "offer", "key": notice["key"], "appId": notice.get("appId") or "unknown"}
                        writer.write(json.dumps(offer).encode() + b"\n")
                        await writer.drain()
                        response = (await asyncio.wait_for(reader.readline(), 20)).decode().strip().split()
                        if (len(response) != 2 or response[0] not in ("full", "title", "off")
                                or response[1] != notice["key"] or self.client is not writer):
                            break
                        mode = response[0]
                    if mode != "off":
                        payload = dict(notice, body="") if mode == "title" else notice
                        writer.write(json.dumps(payload, ensure_ascii=True).encode() + b"\n")
                        await writer.drain()
                        ack = await asyncio.wait_for(reader.readline(), 20)
                        if ack.strip() != notice["key"].encode() or self.client is not writer:
                            break
                        self.delivered += 1
                    else:
                        self.filtered += 1
                    if self.queue and self.queue[0][1] is notice:
                        self.queue.popleft()
                    self.status()
                else:
                    self.signal.clear()
                    try:
                        await asyncio.wait_for(self.signal.wait(), 15)
                    except asyncio.TimeoutError:
                        writer.write(b"PING\n")
                        await writer.drain()
                        if await asyncio.wait_for(reader.readline(), 12) != b"PONG\n":
                            break
        except (OSError, asyncio.TimeoutError, ValueError):
            pass
        finally:
            if self.client is writer:
                self.client = None
                self.status()
            writer.close()

    async def run(self):
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.minimum_version = ssl.TLSVersion.TLSv1_2
        ctx.load_cert_chain(ROOT / "cert.pem", ROOT / "key.pem")
        self.status()
        await asyncio.gather(listen_on_lan(self, ctx, PORT), self.watch())


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("command", choices=["pair", "serve"])
    parser.add_argument("--host")
    parser.add_argument("--adb")
    args = parser.parse_args()
    if args.command == "pair":
        provision(args.host, args.adb)
    else:
        asyncio.run(Bridge(json.loads(CONFIG.read_text())).run())
