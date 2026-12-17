# SPDX-License-Identifier: AGPL-3.0-or-later
"""Без полей через Print Schema (PrintTicket) — открытый способ Windows.

В открытой части DEVMODE переключателя «без полей» нет: у драйвера Epson он
живёт в закрытом хвосте DEVMODE, у класс-драйвера Microsoft IPP (Windows 11,
Mopria) — в PrintTicket. Документированный путь для любого драйвера:
DEVMODE → PrintTicket (PTConvertDevModeToPrintTicket), слить с дельтой
psk:PageBorderless = psk:Borderless (PTMergeAndValidatePrintTicket),
вернуть в DEVMODE (PTConvertPrintTicketToDevMode). Если драйвер такого не
умеет, слияние вернёт S_PT_CONFLICT_RESOLVED и уберёт пункт — это видно
в итоговом билете.

Ссылки: Print Schema Specification (Microsoft), функции prntvpt.h.
"""

from __future__ import annotations

import re
import sys

PSF = "http://schemas.microsoft.com/windows/2003/08/printing/printschemaframework"
PSK = "http://schemas.microsoft.com/windows/2003/08/printing/printschemakeywords"

S_PT_NO_CONFLICT = 0x40001
S_PT_CONFLICT_RESOLVED = 0x40002

K_PT_JOB_SCOPE = 2
K_USER_DEFAULT_DEVMODE = 0


def borderless_delta(enabled: bool = True) -> bytes:
    option = "psk:Borderless" if enabled else "psk:None"
    text = (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        f'<psf:PrintTicket xmlns:psf="{PSF}" xmlns:psk="{PSK}" '
        'xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" '
        'xmlns:xsd="http://www.w3.org/2001/XMLSchema" version="1">\n'
        '  <psf:Feature name="psk:PageBorderless">\n'
        f'    <psf:Option name="{option}"/>\n'
        "  </psf:Feature>\n"
        "</psf:PrintTicket>\n"
    )
    return text.encode("utf-8")


_FEATURE = re.compile(
    r"<(?:\w+:)?Feature\b[^>]*\bname\s*=\s*\"(?:\w+:)?PageBorderless\"[^>]*>(.*?)</(?:\w+:)?Feature>",
    re.S,
)
_OPTION = re.compile(r"<(?:\w+:)?Option\b[^>]*\bname\s*=\s*\"(?:\w+:)?(\w+)\"")


def ticket_borderless(xml: bytes | str) -> bool | None:
    """True/False — что записано в билете; None — драйвер не знает PageBorderless."""
    text = xml.decode("utf-8", "replace") if isinstance(xml, bytes) else xml
    match = _FEATURE.search(text)
    if not match:
        return None
    option = _OPTION.search(match.group(1))
    if not option:
        return None
    return option.group(1) == "Borderless"


def request_borderless(printer_name: str, devmode: bytes) -> tuple[bytes | None, str]:
    """Новый DEVMODE с «без полей» или (None, причина). Только Windows."""
    if sys.platform != "win32":
        return None, "PrintTicket есть только в Windows"
    try:
        return _request_borderless(printer_name, devmode)
    except OSError as exc:
        return None, f"PrintTicket недоступен: {exc}"


def _request_borderless(printer_name: str, devmode: bytes) -> tuple[bytes | None, str]:
    import ctypes
    from ctypes import wintypes

    prntvpt = ctypes.WinDLL("prntvpt.dll")
    ole32 = ctypes.WinDLL("ole32.dll")
    oleaut32 = ctypes.WinDLL("oleaut32.dll")
    kernel32 = ctypes.WinDLL("kernel32.dll")

    HRESULT = ctypes.c_long
    prntvpt.PTOpenProvider.argtypes = [wintypes.LPCWSTR, wintypes.DWORD, ctypes.POINTER(ctypes.c_void_p)]
    prntvpt.PTOpenProvider.restype = HRESULT
    prntvpt.PTCloseProvider.argtypes = [ctypes.c_void_p]
    prntvpt.PTCloseProvider.restype = HRESULT
    prntvpt.PTConvertDevModeToPrintTicket.argtypes = [
        ctypes.c_void_p, wintypes.ULONG, ctypes.c_void_p, ctypes.c_int, ctypes.c_void_p,
    ]
    prntvpt.PTConvertDevModeToPrintTicket.restype = HRESULT
    prntvpt.PTMergeAndValidatePrintTicket.argtypes = [
        ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p, ctypes.c_int, ctypes.c_void_p,
        ctypes.POINTER(ctypes.c_void_p),
    ]
    prntvpt.PTMergeAndValidatePrintTicket.restype = HRESULT
    prntvpt.PTConvertPrintTicketToDevMode.argtypes = [
        ctypes.c_void_p, ctypes.c_void_p, ctypes.c_int, ctypes.c_int,
        ctypes.POINTER(wintypes.ULONG), ctypes.POINTER(ctypes.c_void_p), ctypes.POINTER(ctypes.c_void_p),
    ]
    prntvpt.PTConvertPrintTicketToDevMode.restype = HRESULT
    prntvpt.PTReleaseMemory.argtypes = [ctypes.c_void_p]
    prntvpt.PTReleaseMemory.restype = HRESULT
    ole32.CreateStreamOnHGlobal.argtypes = [ctypes.c_void_p, wintypes.BOOL, ctypes.POINTER(ctypes.c_void_p)]
    ole32.CreateStreamOnHGlobal.restype = HRESULT
    ole32.GetHGlobalFromStream.argtypes = [ctypes.c_void_p, ctypes.POINTER(ctypes.c_void_p)]
    ole32.GetHGlobalFromStream.restype = HRESULT
    oleaut32.SysFreeString.argtypes = [ctypes.c_void_p]
    oleaut32.SysFreeString.restype = None
    kernel32.GlobalLock.argtypes = [ctypes.c_void_p]
    kernel32.GlobalLock.restype = ctypes.c_void_p
    kernel32.GlobalUnlock.argtypes = [ctypes.c_void_p]
    kernel32.GlobalUnlock.restype = wintypes.BOOL

    # IStream: 2 Release, 4 Write, 5 Seek, 12 Stat (порядок методов в vtable).
    def method(stream, index, restype, *argtypes):
        vtable = ctypes.cast(stream, ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p))).contents
        prototype = ctypes.WINFUNCTYPE(restype, ctypes.c_void_p, *argtypes)
        return prototype(vtable[index])

    def new_stream():
        stream = ctypes.c_void_p()
        hr = ole32.CreateStreamOnHGlobal(None, True, ctypes.byref(stream))
        if hr < 0 or not stream:
            raise OSError(f"CreateStreamOnHGlobal 0x{hr & 0xFFFFFFFF:08X}")
        return stream

    def release(stream):
        if stream:
            method(stream, 2, wintypes.ULONG)(stream)

    def rewind(stream):
        seek = method(stream, 5, HRESULT, ctypes.c_longlong, wintypes.DWORD, ctypes.c_void_p)
        seek(stream, 0, 0, None)

    def write(stream, data: bytes):
        fn = method(stream, 4, HRESULT, ctypes.c_void_p, wintypes.ULONG, ctypes.POINTER(wintypes.ULONG))
        done = wintypes.ULONG(0)
        buf = ctypes.create_string_buffer(data, len(data))
        hr = fn(stream, buf, len(data), ctypes.byref(done))
        if hr < 0:
            raise OSError(f"IStream::Write 0x{hr & 0xFFFFFFFF:08X}")

    def read_all(stream) -> bytes:
        class StatStg(ctypes.Structure):
            _fields_ = [
                ("pwcsName", ctypes.c_void_p), ("type", wintypes.DWORD), ("cbSize", ctypes.c_ulonglong),
                ("mtime", ctypes.c_ulonglong), ("ctime", ctypes.c_ulonglong), ("atime", ctypes.c_ulonglong),
                ("grfMode", wintypes.DWORD), ("grfLocksSupported", wintypes.DWORD),
                ("clsid", ctypes.c_byte * 16), ("grfStateBits", wintypes.DWORD), ("reserved", wintypes.DWORD),
            ]

        stat = StatStg()
        method(stream, 12, HRESULT, ctypes.c_void_p, wintypes.DWORD)(stream, ctypes.byref(stat), 1)
        hglobal = ctypes.c_void_p()
        ole32.GetHGlobalFromStream(stream, ctypes.byref(hglobal))
        pointer = kernel32.GlobalLock(hglobal)
        try:
            return ctypes.string_at(pointer, int(stat.cbSize)) if pointer else b""
        finally:
            kernel32.GlobalUnlock(hglobal)

    # PrintTicket работает через COM: поток должен быть инициализирован (окно печатает в фоне).
    ole32.CoInitializeEx.argtypes = [ctypes.c_void_p, wintypes.DWORD]
    ole32.CoInitializeEx.restype = HRESULT
    ole32.CoUninitialize.argtypes = []
    ole32.CoUninitialize.restype = None
    com_ready = ole32.CoInitializeEx(None, 0x2) >= 0  # COINIT_APARTMENTTHREADED
    try:
        return _with_provider(prntvpt, ole32, oleaut32, kernel32, printer_name, devmode,
                              new_stream, release, rewind, write, read_all)
    finally:
        if com_ready:
            ole32.CoUninitialize()


def _with_provider(prntvpt, ole32, oleaut32, kernel32, printer_name, devmode,
                   new_stream, release, rewind, write, read_all):
    import ctypes
    from ctypes import wintypes

    provider = ctypes.c_void_p()
    hr = prntvpt.PTOpenProvider(printer_name, 1, ctypes.byref(provider))
    if hr < 0:
        return None, f"драйвер не открыл PrintTicket (0x{hr & 0xFFFFFFFF:08X})"
    base = delta = merged = None
    try:
        base, delta, merged = new_stream(), new_stream(), new_stream()
        source = ctypes.create_string_buffer(devmode, len(devmode))
        hr = prntvpt.PTConvertDevModeToPrintTicket(provider, len(devmode), source, K_PT_JOB_SCOPE, base)
        if hr < 0:
            return None, f"DEVMODE не перевёлся в PrintTicket (0x{hr & 0xFFFFFFFF:08X})"
        rewind(base)
        write(delta, borderless_delta(True))
        rewind(delta)
        error = ctypes.c_void_p()
        hr = prntvpt.PTMergeAndValidatePrintTicket(provider, base, delta, K_PT_JOB_SCOPE, merged, ctypes.byref(error))
        if error:
            oleaut32.SysFreeString(error)
        if hr < 0:
            return None, f"драйвер отклонил PrintTicket (0x{hr & 0xFFFFFFFF:08X})"
        ticket = read_all(merged)
        if ticket_borderless(ticket) is not True:
            return None, "драйвер не поддерживает psk:PageBorderless для этого листа"
        rewind(merged)
        size = wintypes.ULONG(0)
        out = ctypes.c_void_p()
        error = ctypes.c_void_p()
        hr = prntvpt.PTConvertPrintTicketToDevMode(
            provider, merged, K_USER_DEFAULT_DEVMODE, K_PT_JOB_SCOPE,
            ctypes.byref(size), ctypes.byref(out), ctypes.byref(error),
        )
        if error:
            oleaut32.SysFreeString(error)
        if hr < 0 or not out:
            return None, f"PrintTicket не перевёлся в DEVMODE (0x{hr & 0xFFFFFFFF:08X})"
        try:
            return ctypes.string_at(out, size.value), "PrintTicket: psk:PageBorderless = Borderless"
        finally:
            prntvpt.PTReleaseMemory(out)
    finally:
        for stream in (base, delta, merged):
            release(stream)
        prntvpt.PTCloseProvider(provider)
