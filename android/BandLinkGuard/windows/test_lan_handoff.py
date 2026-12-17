"""Regression check for a live handoff with a notification awaiting acknowledgement."""
import asyncio
import datetime as dt
import ipaddress
import secrets
import socket
import ssl
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID

import lan_bridge
import lan_discovery


def tls_contexts(folder):
    key = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "localhost")])
    now = dt.datetime.now(dt.timezone.utc)
    cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
            .serial_number(x509.random_serial_number()).not_valid_before(now - dt.timedelta(minutes=1))
            .not_valid_after(now + dt.timedelta(hours=1))
            .add_extension(x509.SubjectAlternativeName([x509.DNSName("localhost")]), critical=False)
            .sign(key, hashes.SHA256()))
    pem = folder / "test.pem"
    pem.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
    private = folder / "test.key"
    private.write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                         serialization.NoEncryption()))
    server = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    server.load_cert_chain(pem, private)
    return server, ssl.create_default_context(cafile=str(pem))


class HandoffTest(unittest.IsolatedAsyncioTestCase):
    async def test_overlap_unplug_retry_and_new_delivery(self):
        wifi = ipaddress.IPv4Interface("127.0.0.1/8")
        ethernet = ipaddress.IPv4Interface("127.0.0.2/8")
        active = {wifi}
        advertised = set()
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            server_tls, client_tls = tls_contexts(folder)
            with (patch.object(lan_bridge, "ROOT", folder),
                  patch.object(lan_bridge, "STATUS", folder / "status.json"),
                  patch.object(lan_discovery, "RECHECK_SECONDS", 0.05),
                  patch.object(lan_discovery.LanAdapters, "addresses", side_effect=lambda: active.copy()),
                  patch.object(lan_discovery, "broadcast_presence", side_effect=lambda addr, *_: advertised.add(addr))):
                token = secrets.token_hex(32)
                bridge = lan_bridge.Bridge({"token": token})
                bridge.status = lambda: None  # Late socket callbacks must never touch desktop status files.
                with socket.socket() as probe:
                    probe.bind((str(wifi.ip), 0))
                    port = probe.getsockname()[1]
                task = asyncio.create_task(lan_discovery.listen_on_lan(bridge, server_tls, port))
                writers = []
                async def connect(addr):
                    reader, writer = await asyncio.open_connection(str(addr.ip), port, ssl=client_tls, server_hostname="localhost")
                    writers.append(writer)
                    writer.write(token.encode() + b"\n")
                    await writer.drain()
                    self.assertEqual(await asyncio.wait_for(reader.readline(), 3), b"OK\n")
                    return reader, writer

                async def wait_for(condition):
                    async with asyncio.timeout(5):
                        while not condition():
                            await asyncio.sleep(.025)

                def enqueue(key):
                    bridge.queue.append((time.monotonic(), {"key": key}))
                    bridge.signal.set()

                try:
                    await wait_for(lambda: wifi in advertised)
                    read_wifi, _ = await connect(wifi)
                    active.add(ethernet)
                    await asyncio.sleep(.15)
                    # The second listener is reachable even while the first session is live.
                    probe_reader, probe_writer = await asyncio.open_connection(str(ethernet.ip), port,
                        ssl=client_tls, server_hostname="localhost")
                    probe_writer.write(b"incorrect-token\n")
                    self.assertEqual(await asyncio.wait_for(probe_reader.read(1), 3), b"")
                    probe_writer.close()
                    enqueue("first")
                    self.assertIn(b'"first"', await asyncio.wait_for(read_wifi.readline(), 3))
                    # Lose the old interface before its ACK. The second address is already up.
                    active.remove(wifi)
                    await wait_for(lambda: ethernet in advertised)
                    read_eth, write_eth = await connect(ethernet)
                    self.assertIn(b'"first"', await asyncio.wait_for(read_eth.readline(), 3))
                    write_eth.write(b"first\n")
                    await wait_for(lambda: bridge.delivered == 1)
                    with self.assertRaises(OSError):
                        await asyncio.open_connection(str(wifi.ip), port)
                    active.add(wifi)
                    await asyncio.sleep(.15)
                    enqueue("second")
                    self.assertIn(b'"second"', await asyncio.wait_for(read_eth.readline(), 3))
                    write_eth.write(b"second\n")
                    await wait_for(lambda: bridge.delivered == 2)
                    advertised.clear()
                    active.remove(ethernet)
                    await wait_for(lambda: wifi in advertised)
                    read_again, write_again = await connect(wifi)
                    enqueue("third")
                    self.assertIn(b'"third"', await asyncio.wait_for(read_again.readline(), 3))
                    write_again.write(b"third\n")
                    await wait_for(lambda: bridge.delivered == 3)
                    self.assertFalse(bridge.queue)
                    self.assertFalse(task.done())
                finally:
                    for writer in writers:
                        writer.close()
                    task.cancel()
                    await asyncio.gather(task, return_exceptions=True)


if __name__ == "__main__":
    unittest.main()
