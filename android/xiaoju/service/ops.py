"""Offline operations. No public administration endpoint; never overwrite a live database."""
from __future__ import annotations

import argparse
from contextlib import closing
import hashlib
import json
import os
import secrets
import shutil
import sqlite3
from datetime import datetime, timezone
from pathlib import Path


def check_database(path: Path):
    with closing(sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True)) as db:
        if db.execute("PRAGMA quick_check").fetchone()[0] != "ok" or db.execute("PRAGMA foreign_key_check").fetchone():
            raise ValueError("Database integrity check failed")


def file_hash(path: Path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def backup(source: Path, destination: Path):
    if not source.is_file():
        raise ValueError("Source database does not exist")
    destination.mkdir(parents=True, exist_ok=True, mode=0o700)
    name = "xiaoju-" + datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ") + "-" + secrets.token_hex(4) + ".sqlite3"
    target = destination / name
    # Exclusive creation prevents accidental replacement, including via a pre-existing symlink.
    with target.open("xb"):
        pass
    os.chmod(target, 0o600)
    try:
        with closing(sqlite3.connect(source.resolve().as_uri() + "?mode=ro", uri=True)) as read:
            with closing(sqlite3.connect(target)) as write:
                read.backup(write)
        check_database(target)
        manifest = {"file": target.name, "sha256": file_hash(target), "created_utc": datetime.now(timezone.utc).isoformat(), "format": 1}
        metadata = target.with_suffix(".manifest.json")
        with metadata.open("x", encoding="utf-8") as stream:
            json.dump(manifest, stream, indent=2)
        os.chmod(metadata, 0o600)
        return metadata
    except Exception:
        # Keep a failed copy for diagnosis; no automatic deletion of operator data.
        raise


def verify(manifest: Path):
    data = json.loads(manifest.read_text(encoding="utf-8"))
    name = data.get("file")
    if not isinstance(name, str) or Path(name).name != name or "/" in name or "\\" in name:
        raise ValueError("Invalid backup filename")
    source = manifest.parent / name
    if file_hash(source) != data.get("sha256"):
        raise ValueError("Backup checksum does not match")
    check_database(source)
    return source


def restore(manifest: Path, target: Path):
    source = verify(manifest)
    target.parent.mkdir(parents=True, exist_ok=True)
    with source.open("rb") as read, target.open("xb") as write:
        shutil.copyfileobj(read, write)
    os.chmod(target, 0o600)
    check_database(target)
    return target


def init_secrets(directory: Path):
    directory.mkdir(parents=True, exist_ok=True, mode=0o700)
    for name in ("proxy_secret", "ip_secret"):
        path = directory / name
        with path.open("x", encoding="ascii") as stream:
            stream.write(secrets.token_urlsafe(48))
        os.chmod(path, 0o600)


def main():
    parser = argparse.ArgumentParser()
    commands = parser.add_subparsers(dest="command", required=True)
    command = commands.add_parser("backup")
    command.add_argument("--database", type=Path, required=True)
    command.add_argument("--destination", type=Path, required=True)
    command = commands.add_parser("verify")
    command.add_argument("manifest", type=Path)
    command = commands.add_parser("restore-new")
    command.add_argument("manifest", type=Path)
    command.add_argument("--target", type=Path, required=True)
    command = commands.add_parser("init-secrets")
    command.add_argument("--directory", type=Path, required=True)
    args = parser.parse_args()
    if args.command == "backup":
        print(backup(args.database, args.destination))
    elif args.command == "verify":
        verify(args.manifest); print("Backup verified; no database contents printed.")
    elif args.command == "restore-new":
        print(restore(args.manifest, args.target))
    else:
        init_secrets(args.directory); print("Private proxy and rate-limit secrets created; values not printed.")


if __name__ == "__main__":
    main()
