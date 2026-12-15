# SPDX-License-Identifier: AGPL-3.0-or-later
"""Куда уходит задание: Wi‑Fi на порт 9100 или очередь Windows (USB и сеть)."""

from __future__ import annotations

import select
import socket
import threading
from dataclasses import dataclass

from . import winprint


@dataclass(frozen=True)
class Target:
    kind: str
    host: str = ""
    port: int = 9100
    name: str = ""

    def label(self) -> str:
        if self.kind == "tcp":
            return f"{self.host}:{self.port}"
        return self.name


def parse_target(data: dict) -> Target:
    kind = data.get("kind")
    if kind == "tcp":
        host = str(data.get("host", "")).strip().rstrip(".")
        port = int(data.get("port") or 9100)
        if not _valid_host(host) or not 1 <= port <= 65535:
            raise ValueError("укажите адрес принтера, например 192.168.1.20")
        return Target("tcp", host=host, port=port)
    if kind == "windows":
        name = str(data.get("name", "")).strip()
        if not name or any(char in name for char in "\r\n\x00"):
            raise ValueError("выберите очередь принтера Windows")
        return Target("windows", name=name)
    raise ValueError("неизвестный способ печати")


def _valid_host(host: str) -> bool:
    if not host or len(host) > 253:
        return False
    return not any(char in host for char in " \t\r\n/\\@")


def transmit(target: Target, payload: bytes) -> None:
    if target.kind == "tcp":
        send_tcp(target.host, target.port, payload)
        return
    if target.kind == "windows":
        winprint.write_raw(target.name, payload)
        return
    raise ValueError("неизвестный способ печати")


def send_tcp(host: str, port: int, payload: bytes, timeout: float = 180) -> None:
    try:
        sock = socket.create_connection((host, port), timeout=12)
    except TimeoutError as exc:
        raise ConnectionError(
            f"принтер {host}:{port} не ответил. Проверьте, что компьютер и L3260 в одной сети Wi‑Fi."
        ) from exc
    except OSError as exc:
        raise ConnectionError(
            f"нет связи с {host}:{port}. Для Wi‑Fi нужен порт 9100, его L3260 открывает сам."
        ) from exc
    stop = threading.Event()
    drainer = threading.Thread(target=_drain, args=(sock, stop), daemon=True)
    drainer.start()
    try:
        sock.settimeout(timeout)
        view = memoryview(payload)
        sent = 0
        while sent < len(view):
            written = sock.send(view[sent : sent + 256 * 1024])
            if written <= 0:
                raise ConnectionError("принтер закрыл соединение")
            sent += written
        try:
            sock.shutdown(socket.SHUT_WR)
        except OSError:
            pass
    except TimeoutError as exc:
        raise ConnectionError("принтер перестал принимать данные посреди листа") from exc
    except OSError as exc:
        raise ConnectionError(f"обрыв связи с принтером: {exc}") from exc
    finally:
        stop.set()
        drainer.join(timeout=2)
        sock.close()


def _drain(sock: socket.socket, stop: threading.Event) -> None:
    while not stop.is_set():
        try:
            ready, _, _ = select.select([sock], [], [], 0.2)
        except (OSError, ValueError):
            return
        if not ready:
            continue
        try:
            incoming = sock.recv(65536)
        except OSError:
            return
        if not incoming:
            return
