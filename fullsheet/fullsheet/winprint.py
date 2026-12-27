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


def print_via_driver(printer_name: str, image, paper_id: str, borderless: bool, copies: int) -> str:
    """Печать тем же путём, что системный диалог Windows: через драйвер Epson, не RAW.

    Очередь Windows 11 (WSD, EpsonNet Print, монитор языка) принимает RAW ESC/P-R,
    пишет в учёте «отправлено» и не отдаёт эти байты в механизм. Драйвер Epson
    такие задания печатает.
    """
    if sys.platform != "win32":
        raise ConnectionError("печать через драйвер Windows доступна только в Windows")
    return _print_via_driver(printer_name, image, paper_id, borderless, copies)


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


def _devmode_type():
    import ctypes
    from ctypes import wintypes

    class DevmodeW(ctypes.Structure):
        _fields_ = [
            ("dmDeviceName", wintypes.WCHAR * 32),
            ("dmSpecVersion", wintypes.WORD),
            ("dmDriverVersion", wintypes.WORD),
            ("dmSize", wintypes.WORD),
            ("dmDriverExtra", wintypes.WORD),
            ("dmFields", wintypes.DWORD),
            ("dmOrientation", wintypes.SHORT),
            ("dmPaperSize", wintypes.SHORT),
            ("dmPaperLength", wintypes.SHORT),
            ("dmPaperWidth", wintypes.SHORT),
            ("dmScale", wintypes.SHORT),
            ("dmCopies", wintypes.SHORT),
            ("dmDefaultSource", wintypes.SHORT),
            ("dmPrintQuality", wintypes.SHORT),
            ("dmColor", wintypes.SHORT),
            ("dmDuplex", wintypes.SHORT),
            ("dmYResolution", wintypes.SHORT),
            ("dmTTOption", wintypes.SHORT),
            ("dmCollate", wintypes.SHORT),
            ("dmFormName", wintypes.WCHAR * 32),
            ("dmLogPixels", wintypes.WORD),
            ("dmBitsPerPel", wintypes.DWORD),
            ("dmPelsWidth", wintypes.DWORD),
            ("dmPelsHeight", wintypes.DWORD),
            ("dmDisplayFlags", wintypes.DWORD),
            ("dmDisplayFrequency", wintypes.DWORD),
            ("dmICMMethod", wintypes.DWORD),
            ("dmICMIntent", wintypes.DWORD),
            ("dmMediaType", wintypes.DWORD),
            ("dmDitherType", wintypes.DWORD),
            ("dmReserved1", wintypes.DWORD),
            ("dmReserved2", wintypes.DWORD),
            ("dmPanningWidth", wintypes.DWORD),
            ("dmPanningHeight", wintypes.DWORD),
        ]

    return DevmodeW


def _driver_forms(winspool, printer_name: str) -> tuple[list[int], list[str]]:
    import ctypes
    from ctypes import wintypes

    winspool.DeviceCapabilitiesW.argtypes = [
        wintypes.LPCWSTR,
        wintypes.LPCWSTR,
        wintypes.WORD,
        ctypes.c_void_p,
        ctypes.c_void_p,
    ]
    winspool.DeviceCapabilitiesW.restype = ctypes.c_int
    count = winspool.DeviceCapabilitiesW(printer_name, None, 16, None, None)
    if count <= 0:
        return [], []
    papers = (wintypes.WORD * count)()
    winspool.DeviceCapabilitiesW(printer_name, None, 2, ctypes.cast(papers, ctypes.c_void_p), None)
    buffer = ctypes.create_unicode_buffer(64 * count)
    winspool.DeviceCapabilitiesW(printer_name, None, 16, buffer, None)
    text = ctypes.wstring_at(ctypes.addressof(buffer), 64 * count)
    names = [text[index * 64 : (index + 1) * 64].split("\x00", 1)[0] for index in range(count)]
    return [int(papers[index]) for index in range(count)], names


def _bitmap(image) -> tuple[bytes, bytes, int, int]:
    import struct

    rgb = image.convert("RGB")
    width, height = rgb.size
    raw = rgb.tobytes()
    row_bytes = width * 3
    pad = (4 - (row_bytes % 4)) % 4
    stride = row_bytes + pad
    pixels = bytearray()
    for y in range(height - 1, -1, -1):
        start = y * row_bytes
        line = raw[start : start + row_bytes]
        swapped = bytearray(row_bytes)
        swapped[0::3] = line[2::3]
        swapped[1::3] = line[1::3]
        swapped[2::3] = line[0::3]
        pixels += swapped
        if pad:
            pixels += b"\x00" * pad
    header = struct.pack("<IiiHHIIiiII", 40, width, height, 1, 24, 0, stride * height, 0, 0, 0, 0)
    return header, bytes(pixels), width, height


def _print_via_driver(printer_name: str, image, paper_id: str, borderless: bool, copies: int) -> str:
    import ctypes
    from ctypes import wintypes

    from .forms import choose_form, is_borderless_name

    winspool = ctypes.WinDLL("winspool.drv", use_last_error=True)
    gdi = ctypes.WinDLL("gdi32", use_last_error=True)
    _bind(winspool, ctypes, wintypes)
    winspool.DocumentPropertiesW.argtypes = [
        ctypes.c_void_p,
        wintypes.HANDLE,
        wintypes.LPCWSTR,
        ctypes.c_void_p,
        ctypes.c_void_p,
        wintypes.DWORD,
    ]
    winspool.DocumentPropertiesW.restype = ctypes.c_long

    handle = wintypes.HANDLE()
    if not winspool.OpenPrinterW(printer_name, ctypes.byref(handle), None):
        raise ConnectionError(f"Windows не открыла очередь «{printer_name}»")
    try:
        size = winspool.DocumentPropertiesW(None, handle, printer_name, None, None, 0)
        if size <= 0:
            raise ConnectionError("драйвер Epson не отдал параметры страницы")
        buffer = ctypes.create_string_buffer(size)
        if winspool.DocumentPropertiesW(None, handle, printer_name, buffer, None, 2) < 0:
            raise ConnectionError("драйвер Epson не прочитал параметры страницы")
        devmode = _devmode_type().from_buffer(buffer)
        ids, names = _driver_forms(winspool, printer_name)
        chosen = choose_form(names, paper_id, borderless)
        form_name = ""
        if chosen is not None:
            devmode.dmFields |= 0x1 | 0x2 | 0x100
            devmode.dmOrientation = 1
            devmode.dmPaperSize = ids[chosen]
            devmode.dmCopies = max(1, min(copies, 20))
            form_name = names[chosen]
            if winspool.DocumentPropertiesW(None, handle, printer_name, buffer, buffer, 2 | 8) < 0:
                raise ConnectionError(f"драйвер Epson не принял формат «{form_name}»")
        gdi.CreateDCW.argtypes = [wintypes.LPCWSTR, wintypes.LPCWSTR, wintypes.LPCWSTR, ctypes.c_void_p]
        gdi.CreateDCW.restype = wintypes.HANDLE
        gdi.DeleteDC.argtypes = [wintypes.HANDLE]
        gdi.DeleteDC.restype = wintypes.BOOL
        gdi.StartDocW.argtypes = [wintypes.HANDLE, ctypes.c_void_p]
        gdi.StartDocW.restype = ctypes.c_int
        gdi.EndDoc.argtypes = [wintypes.HANDLE]
        gdi.EndDoc.restype = ctypes.c_int
        gdi.StartPage.argtypes = [wintypes.HANDLE]
        gdi.StartPage.restype = ctypes.c_int
        gdi.EndPage.argtypes = [wintypes.HANDLE]
        gdi.EndPage.restype = ctypes.c_int
        gdi.GetDeviceCaps.argtypes = [wintypes.HANDLE, ctypes.c_int]
        gdi.GetDeviceCaps.restype = ctypes.c_int
        gdi.StretchDIBits.argtypes = [
            wintypes.HANDLE,
            ctypes.c_int,
            ctypes.c_int,
            ctypes.c_int,
            ctypes.c_int,
            ctypes.c_int,
            ctypes.c_int,
            ctypes.c_int,
            ctypes.c_int,
            ctypes.c_void_p,
            ctypes.c_void_p,
            ctypes.c_uint,
            wintypes.DWORD,
        ]
        gdi.StretchDIBits.restype = ctypes.c_int

        dc = gdi.CreateDCW("WINSPOOL", printer_name, None, buffer)
        if not dc:
            raise ConnectionError("Windows не открыла контекст печати драйвера Epson")
        try:
            class DocInfo(ctypes.Structure):
                _fields_ = [
                    ("cbSize", ctypes.c_int),
                    ("lpszDocName", wintypes.LPCWSTR),
                    ("lpszOutput", wintypes.LPCWSTR),
                    ("lpszDatatype", wintypes.LPCWSTR),
                    ("fwType", wintypes.DWORD),
                ]

            info = DocInfo(ctypes.sizeof(DocInfo), "Во весь лист", None, None, 0)
            if gdi.StartDocW(dc, ctypes.byref(info)) <= 0:
                raise ConnectionError("драйвер Epson не начал документ")
            try:
                header, pixels, width, height = _bitmap(image)
                info_buf = ctypes.create_string_buffer(header)
                pixel_buf = ctypes.create_string_buffer(pixels)
                page_w = gdi.GetDeviceCaps(dc, 8) or width
                page_h = gdi.GetDeviceCaps(dc, 10) or height
                repeats = 1 if chosen is not None else copies
                for _copy in range(repeats):
                    if gdi.StartPage(dc) <= 0:
                        raise ConnectionError("драйвер Epson не начал страницу")
                    drawn = gdi.StretchDIBits(
                        dc,
                        0,
                        0,
                        page_w,
                        page_h,
                        0,
                        0,
                        width,
                        height,
                        pixel_buf,
                        info_buf,
                        0,
                        0x00CC0020,
                    )
                    if drawn <= 0:
                        raise ConnectionError("драйвер Epson не принял изображение")
                    if gdi.EndPage(dc) <= 0:
                        raise ConnectionError("драйвер Epson не закрыл страницу")
            finally:
                gdi.EndDoc(dc)
        finally:
            gdi.DeleteDC(dc)
    finally:
        winspool.ClosePrinter(handle)

    if chosen is None:
        return (
            "В драйвере Epson нет этого формата, поэтому лист ушёл с бумагой, "
            "которая выбрана в свойствах принтера. Если на экране принтера вопрос о бумаге, нажмите OK."
        )
    if borderless and is_borderless_name(form_name):
        return f"Драйвер Epson, формат «{form_name}». Если на экране принтера вопрос о бумаге, нажмите OK."
    if borderless:
        return (
            f"Драйвер Epson печатает формат «{form_name}» с полями около 3 мм: "
            "варианта без полей в этом драйвере нет. Если на экране принтера вопрос о бумаге, нажмите OK."
        )
    return f"Драйвер Epson, формат «{form_name}». Если на экране принтера вопрос о бумаге, нажмите OK."
