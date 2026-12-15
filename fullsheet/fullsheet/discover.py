# SPDX-License-Identifier: AGPL-3.0-or-later
"""Поиск L3260 в локальной сети: mDNS и очереди Windows."""

from __future__ import annotations

import threading
import time

from . import winprint

_TYPES = (
    "_pdl-datastream._tcp.local.",
    "_ipp._tcp.local.",
    "_printer._tcp.local.",
)

_cache_lock = threading.Lock()
_cache: dict = {"at": 0.0, "items": []}


def list_printers(scan: bool = True, timeout: float = 1.4, force: bool = False) -> list[dict]:
    now = time.time()
    with _cache_lock:
        if scan and not force and now - _cache["at"] < 15:
            return list(_cache["items"])
    network = _browse(timeout) if scan else []
    queued = winprint.list_printers()
    items = _merge(network, queued)
    if scan:
        with _cache_lock:
            _cache["at"] = time.time()
            _cache["items"] = items
    return items


def _merge(network: list[dict], queued: list[dict]) -> list[dict]:
    items = network + queued
    items.sort(key=lambda item: (not item.get("preferred"), item.get("label", "").lower()))
    return items


def _browse(timeout: float) -> list[dict]:
    try:
        from zeroconf import ServiceBrowser, Zeroconf
    except ImportError:
        return []
    zeroconf = Zeroconf()
    listener = _Names()
    browser = None
    try:
        browser = ServiceBrowser(zeroconf, list(_TYPES), listener)
        time.sleep(max(0.3, timeout))
        return _resolve(zeroconf, listener.found)
    except Exception:
        return []
    finally:
        if browser is not None:
            try:
                browser.cancel()
            except Exception:
                pass
        zeroconf.close()


class _Names:
    def __init__(self) -> None:
        self.found: list[tuple[str, str]] = []

    def add_service(self, zeroconf, type_: str, name: str) -> None:
        self.found.append((type_, name))

    def update_service(self, zeroconf, type_: str, name: str) -> None:
        return None

    def remove_service(self, zeroconf, type_: str, name: str) -> None:
        return None


def _text(value) -> str:
    if value is None:
        return ""
    if isinstance(value, bytes):
        return value.decode("utf-8", "replace")
    return str(value)


def _resolve(zeroconf, found: list[tuple[str, str]]) -> list[dict]:
    by_host: dict[str, dict] = {}
    for type_, name in found[:12]:
        try:
            info = zeroconf.get_service_info(type_, name, timeout=800)
        except Exception:
            info = None
        if info is None:
            continue
        addresses = []
        try:
            addresses = list(info.parsed_addresses())
        except Exception:
            addresses = []
        if not addresses:
            continue
        props = {}
        for key, value in (info.properties or {}).items():
            props[_text(key)] = _text(value)
        label = props.get("ty") or props.get("product") or props.get("usb_MDL") or name
        label = label.strip("()")
        host = addresses[0]
        port = 9100 if type_.startswith("_pdl-datastream") else int(info.port or 9100)
        if not type_.startswith("_pdl-datastream"):
            # IPP и Bonjour сообщают другой порт. Печать ESC/P-R идёт на 9100.
            port = 9100
        blob = f"{label} {name} {props.get('usb_MDL', '')}".upper()
        preferred = "L3260" in blob or "EPSON" in blob
        current = by_host.get(host)
        record = {
            "kind": "tcp",
            "host": host,
            "port": port,
            "label": label or host,
            "detail": f"Wi‑Fi · {host}",
            "preferred": preferred,
            "connection": "wifi",
        }
        if current is None or (preferred and not current.get("preferred")):
            by_host[host] = record
    return list(by_host.values())
