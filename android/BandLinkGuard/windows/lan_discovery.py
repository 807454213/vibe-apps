"""Track IPv4 addresses on active physical Ethernet and Wi-Fi adapters and advertise the TLS listener."""
import asyncio
import hashlib
import hmac
import ipaddress
import json
import os
from pathlib import Path
import socket
import subprocess
import time

import psutil


RECHECK_SECONDS = 3


class LanAdapters:
    def __init__(self):
        self.physical = set()
        self.last_names = None
        self.refresh_after = 0

    def addresses(self):
        all_addresses = psutil.net_if_addrs()
        names = set(all_addresses)
        now = time.monotonic()
        if names != self.last_names or now >= self.refresh_after:
            # Query hardware metadata only at startup, on inventory changes, or once a minute.
            # psutil supplies current link state and addresses on every pass.
            self.last_names = names
            try:
                self.physical = physical_adapter_names()
                self.refresh_after = now + 60
            except (OSError, subprocess.SubprocessError, ValueError):
                self.refresh_after = now + RECHECK_SECONDS
        stats = psutil.net_if_stats()
        addresses = set()
        for name in self.physical & names:
            if name not in stats or not stats[name].isup:
                continue
            for addr in all_addresses[name]:
                if addr.family != socket.AF_INET or not addr.netmask:
                    continue
                interface = ipaddress.IPv4Interface(f"{addr.address}/{addr.netmask}")
                if not (interface.ip.is_loopback or interface.ip.is_unspecified or interface.ip.is_link_local):
                    addresses.add(interface)
        return addresses


def physical_adapter_names():
    ps = Path(os.environ["SystemRoot"]) / "System32/WindowsPowerShell/v1.0/powershell.exe"
    command = ("$ErrorActionPreference='Stop'; [Console]::OutputEncoding=[Text.UTF8Encoding]::new($false); "
               "$names=@(Get-NetAdapter -Physical | Where-Object { $_.InterfaceType -in 6,71 } | "
               "Select-Object -ExpandProperty Name); ConvertTo-Json -InputObject $names -Compress")
    result = subprocess.run([str(ps), "-NoProfile", "-NonInteractive", "-Command", command],
                            capture_output=True, check=True, timeout=8, encoding="utf-8",
                            creationflags=subprocess.CREATE_NO_WINDOW)
    return set(json.loads(result.stdout))


def broadcast_presence(interface, port, token, last_peer):
    host = str(interface.ip)
    record = f"WRIST1|{host}|{port}|{int(time.time())}".encode("ascii")
    signature = hmac.new(bytes.fromhex(token), record, hashlib.sha256).hexdigest().encode("ascii")
    payload = record + b"|" + signature
    targets = {str(interface.network.broadcast_address)}
    if last_peer and ipaddress.ip_address(last_peer) in interface.network:
        targets.add(last_peer)
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        sock.bind((host, 0))
        for target in targets:
            try:
                sock.sendto(payload, (target, port + 1))
            except OSError:
                pass


async def listen_on_lan(bridge, tls, port):
    adapters = LanAdapters()
    listeners = {}
    try:
        while True:
            addresses = await asyncio.to_thread(adapters.addresses)
            active = {str(addr.ip) for addr in addresses}
            bound_to = bridge.client.get_extra_info("sockname") if bridge.client else None
            if bridge.client and (not bound_to or bound_to[0] not in active):
                # Drop only the session whose local address disappeared. The unacknowledged
                # queue head remains available on the replacement connection.
                previous = bridge.client
                bridge.client = None
                previous.transport.abort()
                bridge.signal.set()
                bridge.status()
            for host in set(listeners) - active:
                server = listeners.pop(host)
                server.close()
                server.abort_clients()
                await server.wait_closed()
            for addr in addresses:
                host = str(addr.ip)
                if host not in listeners:
                    try:
                        listeners[host] = await asyncio.start_server(bridge.serve, host, port, ssl=tls,
                            ssl_handshake_timeout=6, limit=4096)
                    except OSError:
                        continue
                if bridge.client is None:
                    try:
                        broadcast_presence(addr, port, bridge.cfg["token"], bridge.last_peer)
                    except OSError:
                        pass
            await asyncio.sleep(RECHECK_SECONDS)
    finally:
        for server in listeners.values():
            server.close()
            await server.wait_closed()
