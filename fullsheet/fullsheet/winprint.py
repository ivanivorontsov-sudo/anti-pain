# SPDX-License-Identifier: AGPL-3.0-or-later
"""Очередь печати Windows: RAW-задание уходит в USB или в сетевой порт драйвера."""

from __future__ import annotations

import sys


def list_printers() -> list[dict]:
    if sys.platform != "win32":
        return []
    try:
        return _enum_printers()
    except OSError:
        return []


def write_raw(printer_name: str, payload: bytes) -> None:
    if sys.platform != "win32":
        raise ConnectionError(
            "печать в очередь Windows доступна в самой Windows. "
            "По Wi‑Fi с этой системы укажите адрес принтера."
        )
    _write_raw(printer_name, payload)


def _port_kind(port: str) -> str:
    folded = (port or "").upper()
    if folded.startswith("USB"):
        return "usb"
    if folded.startswith(("IP_", "WSD", "TCP", "LPR")) or "TCP" in folded:
        return "network"
    return "other"


def _preferred(name: str, driver: str, port: str) -> bool:
    blob = f"{name} {driver} {port}".upper()
    return "L3260" in blob or "EPSON" in blob


def _bind(winspool, ctypes, wintypes) -> None:
    winspool.OpenPrinterW.argtypes = [wintypes.LPCWSTR, ctypes.POINTER(wintypes.HANDLE), ctypes.c_void_p]
    winspool.OpenPrinterW.restype = wintypes.BOOL
    winspool.ClosePrinter.argtypes = [wintypes.HANDLE]
    winspool.ClosePrinter.restype = wintypes.BOOL
    winspool.StartDocPrinterW.argtypes = [wintypes.HANDLE, wintypes.DWORD, ctypes.c_void_p]
    winspool.StartDocPrinterW.restype = wintypes.DWORD
    winspool.EndDocPrinter.argtypes = [wintypes.HANDLE]
    winspool.EndDocPrinter.restype = wintypes.BOOL
    winspool.StartPagePrinter.argtypes = [wintypes.HANDLE]
    winspool.StartPagePrinter.restype = wintypes.BOOL
    winspool.EndPagePrinter.argtypes = [wintypes.HANDLE]
    winspool.EndPagePrinter.restype = wintypes.BOOL
    winspool.WritePrinter.argtypes = [
        wintypes.HANDLE,
        ctypes.c_void_p,
        wintypes.DWORD,
        ctypes.POINTER(wintypes.DWORD),
    ]
    winspool.WritePrinter.restype = wintypes.BOOL
    winspool.EnumPrintersW.argtypes = [
        wintypes.DWORD,
        wintypes.LPCWSTR,
        wintypes.DWORD,
        ctypes.c_void_p,
        wintypes.DWORD,
        ctypes.POINTER(wintypes.DWORD),
        ctypes.POINTER(wintypes.DWORD),
    ]
    winspool.EnumPrintersW.restype = wintypes.BOOL


def _enum_printers() -> list[dict]:
    import ctypes
    from ctypes import wintypes

    winspool = ctypes.WinDLL("winspool.drv", use_last_error=True)
    _bind(winspool, ctypes, wintypes)
    flags = 2 | 4  # LOCAL | CONNECTIONS
    level = 2
    needed = wintypes.DWORD(0)
    returned = wintypes.DWORD(0)
    winspool.EnumPrintersW(flags, None, level, None, 0, ctypes.byref(needed), ctypes.byref(returned))
    if needed.value <= 0:
        return []
    buffer = ctypes.create_string_buffer(needed.value)
    if not winspool.EnumPrintersW(
        flags,
        None,
        level,
        buffer,
        needed.value,
        ctypes.byref(needed),
        ctypes.byref(returned),
    ):
        return []

    class PrinterInfo2(ctypes.Structure):
        _fields_ = [
            ("pServerName", wintypes.LPWSTR),
            ("pPrinterName", wintypes.LPWSTR),
            ("pShareName", wintypes.LPWSTR),
            ("pPortName", wintypes.LPWSTR),
            ("pDriverName", wintypes.LPWSTR),
            ("pComment", wintypes.LPWSTR),
            ("pLocation", wintypes.LPWSTR),
            ("pDevMode", ctypes.c_void_p),
            ("pSepFile", wintypes.LPWSTR),
            ("pPrintProcessor", wintypes.LPWSTR),
            ("pDatatype", wintypes.LPWSTR),
            ("pParameters", wintypes.LPWSTR),
            ("pSecurityDescriptor", ctypes.c_void_p),
            ("Attributes", wintypes.DWORD),
            ("Priority", wintypes.DWORD),
            ("DefaultPriority", wintypes.DWORD),
            ("StartTime", wintypes.DWORD),
            ("UntilTime", wintypes.DWORD),
            ("Status", wintypes.DWORD),
            ("cJobs", wintypes.DWORD),
            ("AveragePPM", wintypes.DWORD),
        ]

    rows = ctypes.cast(buffer, ctypes.POINTER(PrinterInfo2))
    found = []
    for index in range(returned.value):
        row = rows[index]
        name = row.pPrinterName or ""
        port = row.pPortName or ""
        driver = row.pDriverName or ""
        if not name:
            continue
        kind = _port_kind(port)
        if kind == "usb":
            detail = f"USB · {port}"
        elif kind == "network":
            detail = f"Очередь Windows · {port}"
        else:
            detail = f"Очередь Windows · {port or driver}"
        found.append(
            {
                "kind": "windows",
                "name": name,
                "label": name,
                "detail": detail,
                "preferred": _preferred(name, driver, port),
                "connection": kind,
            }
        )
    found.sort(key=lambda item: (not item["preferred"], item["label"].lower()))
    return found


def _write_raw(printer_name: str, payload: bytes) -> None:
    import ctypes
    from ctypes import wintypes

    winspool = ctypes.WinDLL("winspool.drv", use_last_error=True)
    _bind(winspool, ctypes, wintypes)

    class DocInfo(ctypes.Structure):
        _fields_ = [
            ("pDocName", wintypes.LPWSTR),
            ("pOutputFile", wintypes.LPWSTR),
            ("pDatatype", wintypes.LPWSTR),
        ]

    handle = wintypes.HANDLE()
    if not winspool.OpenPrinterW(printer_name, ctypes.byref(handle), None):
        raise ConnectionError(f"Windows не открыла очередь «{printer_name}»")
    try:
        info = DocInfo("Во весь лист", None, "RAW")
        job = winspool.StartDocPrinterW(handle, 1, ctypes.byref(info))
        if not job:
            raise ConnectionError(f"Windows не приняла задание для «{printer_name}»")
        try:
            if not winspool.StartPagePrinter(handle):
                raise ConnectionError("очередь не начала страницу")
            try:
                view = memoryview(payload)
                sent = 0
                written = wintypes.DWORD(0)
                while sent < len(view):
                    chunk = bytes(view[sent : sent + 1024 * 1024])
                    buffer = ctypes.create_string_buffer(chunk)
                    if not winspool.WritePrinter(handle, buffer, len(chunk), ctypes.byref(written)):
                        raise ConnectionError("очередь оборвала запись RAW")
                    if written.value <= 0:
                        raise ConnectionError("очередь не приняла данные")
                    sent += written.value
            finally:
                winspool.EndPagePrinter(handle)
        finally:
            winspool.EndDocPrinter(handle)
    finally:
        winspool.ClosePrinter(handle)
