#!/usr/bin/env python3
"""
Localhost RCON console client for Create : Bullet Train Phase 0A Dedicated Server.

Usage:
  # One-shot command(s):
  python scripts/rcon.py "list"
  python scripts/rcon.py "op Dev"
  python scripts/rcon.py "btdebug phase0a build_track 2500"
  python scripts/rcon.py "btdebug phase0a status"
  python scripts/rcon.py "stop"

  # Interactive console mode (no command args):
  python scripts/rcon.py
"""

from __future__ import annotations

import argparse
import socket
import struct
import sys

SERVERDATA_RESPONSE_VALUE = 0
SERVERDATA_EXECCOMMAND = 2
SERVERDATA_AUTH = 3


def send_packet(sock: socket.socket, req_id: int, ptype: int, payload: str) -> None:
    body = payload.encode("utf-8") + b"\x00\x00"
    packet = struct.pack("<iii", len(body) + 8, req_id, ptype) + body
    sock.sendall(packet)


def recv_exact(sock: socket.socket, size: int) -> bytes:
    buf = bytearray()
    while len(buf) < size:
        chunk = sock.recv(size - len(buf))
        if not chunk:
            raise EOFError("RCON connection closed by server")
        buf.extend(chunk)
    return bytes(buf)


def recv_packet(sock: socket.socket) -> tuple[int, int, str]:
    length = struct.unpack("<i", recv_exact(sock, 4))[0]
    data = recv_exact(sock, length)
    req_id, ptype = struct.unpack("<ii", data[:8])
    body = data[8:-2].decode("utf-8", errors="replace")
    return req_id, ptype, body


def exec_command(sock: socket.socket, req_id: int, cmd: str) -> str:
    # Strip leading slash if user typed '/op ...'
    cleaned = cmd.strip()
    if cleaned.startswith("/"):
        cleaned = cleaned[1:]
    send_packet(sock, req_id, SERVERDATA_EXECCOMMAND, cleaned)
    _rid, _ptype, resp = recv_packet(sock)
    return resp


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Send commands to the Phase 0A Dedicated Server over localhost RCON.")
    parser.add_argument("commands", nargs="*", help="Command(s) to execute. Omit for interactive mode.")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=25575)
    parser.add_argument("--password", default="phase0a")
    args = parser.parse_args(argv)

    try:
        sock = socket.create_connection((args.host, args.port), timeout=10.0)
    except OSError as exc:
        print(f"[RCON] Could not connect to {args.host}:{args.port}: {exc}", file=sys.stderr)
        print("[RCON] Ensure runServer is running and run/server.properties has enable-rcon=true.", file=sys.stderr)
        return 1

    with sock:
        send_packet(sock, 1, SERVERDATA_AUTH, args.password)
        req_id, _ptype, _body = recv_packet(sock)
        if req_id == -1:
            print("[RCON] Authentication failed (check rcon.password in run/server.properties).", file=sys.stderr)
            return 1

        next_id = 2
        if args.commands:
            for cmd in args.commands:
                resp = exec_command(sock, next_id, cmd)
                next_id += 1
                if resp:
                    print(resp)
            return 0

        print(f"[RCON] Connected to {args.host}:{args.port}. Type Minecraft commands (Ctrl+C or 'exit' to quit).")
        while True:
            try:
                line = input("rcon> ").strip()
            except (EOFError, KeyboardInterrupt):
                print()
                return 0
            if not line:
                continue
            if line.lower() in {"exit", "quit"}:
                return 0
            try:
                resp = exec_command(sock, next_id, line)
                next_id += 1
                if resp:
                    print(resp)
            except EOFError:
                print("[RCON] Server closed the connection.")
                return 0


if __name__ == "__main__":
    raise SystemExit(main())
