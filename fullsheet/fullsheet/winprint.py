# SPDX-License-Identifier: AGPL-3.0-or-later
"""Очередь печати Windows: RAW-задание уходит в USB или в сетевой порт драйвера."""

from __future__ import annotations

import sys


last_caps = None  # геометрия страницы последней печати через драйвер (для диагностики)


def list_printers() -> list[dict]:
    if sys.platform != "win32":
        return []
    try:
        return _enum_printers()
    except OSError:
        return []


def print_via_driver(
    printer_name: str, image, paper_id: str, borderless: bool, copies: int, output: str | None = None
) -> str:
    """Печать тем же путём, что системный диалог Windows: через драйвер Epson, не RAW.

    Очередь Windows 11 (WSD, EpsonNet Print, монитор языка) принимает RAW ESC/P-R,
    пишет в учёте «отправлено» и не отдаёт эти байты в механизм. Драйвер Epson
    такие задания печатает.
    """
    if sys.platform != "win32":
        raise ConnectionError("печать через драйвер Windows доступна только в Windows")
    return _print_via_driver(printer_name, image, paper_id, borderless, copies, output)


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
    """24-битный DIB снизу вверх (BGR, строки по 4 байта) для StretchDIBits."""
    import struct

    rgb = image.convert("RGB")
    width, height = rgb.size
    stride = (width * 3 + 3) & ~3
    pixels = rgb.tobytes("raw", "BGR", stride, -1)
    header = struct.pack("<IiiHHIIiiII", 40, width, height, 1, 24, 0, stride * height, 0, 0, 0, 0)
    return header, pixels, width, height


def crop_for_page(image, placement):
    """Вырезает из снимка ровно то, что ляжет на страницу (без искажения пропорций)."""
    box = (
        placement.src_x,
        placement.src_y,
        placement.src_x + placement.src_w,
        placement.src_y + placement.src_h,
    )
    if box == (0, 0, image.width, image.height):
        return image
    return image.crop(box)


def _settings_dir():
    import os
    from pathlib import Path

    root = os.environ.get("APPDATA") or os.path.join(os.path.expanduser("~"), ".config")
    return Path(root) / "VoVesList"


def _saved_path(printer_name: str):
    import hashlib

    digest = hashlib.sha1(printer_name.encode("utf-8")).hexdigest()[:16]
    return _settings_dir() / f"devmode-{digest}.bin"


def load_saved_devmode(printer_name: str) -> bytes | None:
    try:
        return _saved_path(printer_name).read_bytes() or None
    except OSError:
        return None


def save_devmode(printer_name: str, data: bytes) -> None:
    path = _saved_path(printer_name)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)


def forget_devmode(printer_name: str) -> None:
    try:
        _saved_path(printer_name).unlink()
    except OSError:
        pass


def _bind_docprops(winspool, ctypes, wintypes) -> None:
    winspool.DocumentPropertiesW.argtypes = [
        ctypes.c_void_p,
        wintypes.HANDLE,
        wintypes.LPCWSTR,
        ctypes.c_void_p,
        ctypes.c_void_p,
        wintypes.DWORD,
    ]
    winspool.DocumentPropertiesW.restype = ctypes.c_long


DM_OUT_BUFFER = 2
DM_IN_PROMPT = 4
DM_IN_BUFFER = 8
IDOK = 1


def _starting_devmode(winspool, ctypes, handle, printer_name: str):
    """DEVMODE драйвера: сохранённый в «Настройках драйвера» или по умолчанию."""
    size = winspool.DocumentPropertiesW(None, handle, printer_name, None, None, 0)
    if size <= 0:
        raise ConnectionError("драйвер принтера не отдал параметры страницы")
    buffer = ctypes.create_string_buffer(size)
    if winspool.DocumentPropertiesW(None, handle, printer_name, buffer, None, DM_OUT_BUFFER) < 0:
        raise ConnectionError("драйвер принтера не прочитал параметры страницы")
    saved = load_saved_devmode(printer_name)
    if saved and len(saved) == size:
        incoming = ctypes.create_string_buffer(saved, size)
        merged = ctypes.create_string_buffer(size)
        if winspool.DocumentPropertiesW(
            None, handle, printer_name, merged, incoming, DM_IN_BUFFER | DM_OUT_BUFFER
        ) >= 0:
            return merged, size, True
    return buffer, size, False


def driver_settings_dialog(printer_name: str, hwnd: int = 0) -> bool:
    """Открывает родные «Настройки печати» драйвера (там у Epson флажок «Без полей»).

    Выбор сохраняется для этой очереди и берётся при каждой печати из программы.
    True — пользователь нажал OK.
    """
    if sys.platform != "win32":
        raise ConnectionError("настройки драйвера есть только в Windows")
    import ctypes
    from ctypes import wintypes

    winspool = ctypes.WinDLL("winspool.drv", use_last_error=True)
    _bind(winspool, ctypes, wintypes)
    _bind_docprops(winspool, ctypes, wintypes)
    handle = wintypes.HANDLE()
    if not winspool.OpenPrinterW(printer_name, ctypes.byref(handle), None):
        raise ConnectionError(f"Windows не открыла очередь «{printer_name}»")
    try:
        current, size, _saved = _starting_devmode(winspool, ctypes, handle, printer_name)
        result = ctypes.create_string_buffer(size)
        answer = winspool.DocumentPropertiesW(
            hwnd or None,
            handle,
            printer_name,
            result,
            current,
            DM_IN_BUFFER | DM_IN_PROMPT | DM_OUT_BUFFER,
        )
        if answer == IDOK:
            save_devmode(printer_name, result.raw[:size])
            return True
        return False
    finally:
        winspool.ClosePrinter(handle)


def compose_note(form_name: str, chosen: bool, borderless: bool, caps, ticket_note: str, saved: bool) -> str:
    """Честный итог для человека: что реально сделал драйвер с полями."""
    from .pagefit import describe_margins

    parts = []
    if chosen:
        parts.append(f"Драйвер, формат «{form_name}».")
    else:
        parts.append("В драйвере нет этого формата: лист ушёл с бумагой из настроек принтера.")
    if saved:
        parts.append("Взяты ваши «Настройки драйвера».")
    if borderless and caps.is_borderless():
        parts.append("Драйвер подтвердил печать без полей: снимок идёт до края листа.")
    elif borderless:
        parts.append(
            f"Драйвер оставил непечатаемые поля ({describe_margins(caps)}): снимок доведён до них, "
            "дальше механизм на этом формате не печатает."
        )
        if ticket_note:
            parts.append(f"({ticket_note}.)")
        parts.append(
            "Чтобы убрать поля: кнопка «Настройки драйвера…» → флажок «Без полей» (программа запомнит), "
            "или печать по Wi‑Fi (ESC/P-R) — там без полей идёт без драйвера."
        )
    else:
        parts.append(f"Поля драйвера: {describe_margins(caps)}.")
    parts.append("Если на экране принтера вопрос о бумаге, нажмите OK.")
    return " ".join(parts)


def _bind_gdi(ctypes, wintypes):
    gdi = ctypes.WinDLL("gdi32", use_last_error=True)
    gdi.CreateDCW.argtypes = [wintypes.LPCWSTR, wintypes.LPCWSTR, wintypes.LPCWSTR, ctypes.c_void_p]
    gdi.CreateDCW.restype = wintypes.HANDLE
    gdi.DeleteDC.argtypes = [wintypes.HANDLE]
    gdi.DeleteDC.restype = wintypes.BOOL
    gdi.StartDocW.argtypes = [wintypes.HANDLE, ctypes.c_void_p]
    gdi.StartDocW.restype = ctypes.c_int
    gdi.EndDoc.argtypes = [wintypes.HANDLE]
    gdi.EndDoc.restype = ctypes.c_int
    gdi.AbortDoc.argtypes = [wintypes.HANDLE]
    gdi.AbortDoc.restype = ctypes.c_int
    gdi.StartPage.argtypes = [wintypes.HANDLE]
    gdi.StartPage.restype = ctypes.c_int
    gdi.EndPage.argtypes = [wintypes.HANDLE]
    gdi.EndPage.restype = ctypes.c_int
    gdi.GetDeviceCaps.argtypes = [wintypes.HANDLE, ctypes.c_int]
    gdi.GetDeviceCaps.restype = ctypes.c_int
    gdi.SetStretchBltMode.argtypes = [wintypes.HANDLE, ctypes.c_int]
    gdi.SetStretchBltMode.restype = ctypes.c_int
    gdi.SetBrushOrgEx.argtypes = [wintypes.HANDLE, ctypes.c_int, ctypes.c_int, ctypes.c_void_p]
    gdi.SetBrushOrgEx.restype = wintypes.BOOL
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
    return gdi


def _driver_devmode(printer_name: str, paper_id: str, borderless: bool, copies: int) -> dict:
    """DEVMODE для задания: формат листа, копии и «без полей» через PrintTicket."""
    import ctypes
    from ctypes import wintypes

    from . import printticket
    from .forms import choose_form

    winspool = ctypes.WinDLL("winspool.drv", use_last_error=True)
    _bind(winspool, ctypes, wintypes)
    _bind_docprops(winspool, ctypes, wintypes)
    handle = wintypes.HANDLE()
    if not winspool.OpenPrinterW(printer_name, ctypes.byref(handle), None):
        raise ConnectionError(f"Windows не открыла очередь «{printer_name}»")
    try:
        start, size, saved = _starting_devmode(winspool, ctypes, handle, printer_name)
        devmode = _devmode_type().from_buffer(start)
        ids, names = _driver_forms(winspool, printer_name)
        chosen = choose_form(names, paper_id, borderless)
        form_name = ""
        buffer = start
        if chosen is not None:
            devmode.dmFields |= 0x1 | 0x2 | 0x100
            devmode.dmOrientation = 1
            devmode.dmPaperSize = ids[chosen]
            devmode.dmCopies = copies
            form_name = names[chosen]
            buffer = ctypes.create_string_buffer(size)
            if winspool.DocumentPropertiesW(
                None, handle, printer_name, buffer, start, DM_IN_BUFFER | DM_OUT_BUFFER
            ) < 0:
                raise ConnectionError(f"драйвер не принял формат «{form_name}»")
        ticket_note = ""
        if borderless:
            ticketed, ticket_note = printticket.request_borderless(printer_name, buffer.raw[:size])
            if ticketed:
                buffer = ctypes.create_string_buffer(ticketed, len(ticketed))
    finally:
        winspool.ClosePrinter(handle)
    return {
        "buffer": buffer,
        "chosen": chosen is not None,
        "form": form_name,
        "ticket": ticket_note,
        "saved": saved,
    }


def driver_page_info(printer_name: str, paper_id: str, borderless: bool) -> dict:
    """Что сделает драйвер с этим листом, без печати: поля из GetDeviceCaps."""
    if sys.platform != "win32":
        raise ConnectionError("проверка драйвера доступна только в Windows")
    import ctypes
    from ctypes import wintypes

    from .pagefit import DeviceCaps

    job = _driver_devmode(printer_name, paper_id, borderless, 1)
    gdi = _bind_gdi(ctypes, wintypes)
    dc = gdi.CreateDCW("WINSPOOL", printer_name, None, job["buffer"])
    if not dc:
        raise ConnectionError("Windows не открыла контекст печати драйвера")
    try:
        caps = DeviceCaps.from_getter(lambda index: gdi.GetDeviceCaps(dc, index))
    finally:
        gdi.DeleteDC(dc)
    return {
        "caps": caps,
        "form": job["form"],
        "chosen": job["chosen"],
        "ticket": job["ticket"],
        "saved": job["saved"],
        "borderless": caps.is_borderless(),
        "note": compose_note(job["form"], job["chosen"], borderless, caps, job["ticket"], job["saved"]),
    }


def _print_via_driver(
    printer_name: str, image, paper_id: str, borderless: bool, copies: int, output: str | None = None
) -> str:
    import ctypes
    from ctypes import wintypes

    from .pagefit import DeviceCaps, place

    global last_caps
    copies = max(1, min(copies, 20))
    job = _driver_devmode(printer_name, paper_id, borderless, copies)
    gdi = _bind_gdi(ctypes, wintypes)
    dc = gdi.CreateDCW("WINSPOOL", printer_name, None, job["buffer"])
    if not dc:
        raise ConnectionError("Windows не открыла контекст печати драйвера")
    try:
        caps = DeviceCaps.from_getter(lambda index: gdi.GetDeviceCaps(dc, index))
        last_caps = caps
        placement = place(caps, image.width, image.height)
        header, pixels, width, height = _bitmap(crop_for_page(image, placement))
        info_buf = ctypes.create_string_buffer(header)
        pixel_buf = ctypes.create_string_buffer(pixels, len(pixels))
        gdi.SetStretchBltMode(dc, 4)  # HALFTONE: плавное масштабирование фото
        gdi.SetBrushOrgEx(dc, 0, 0, None)

        class DocInfo(ctypes.Structure):
            _fields_ = [
                ("cbSize", ctypes.c_int),
                ("lpszDocName", wintypes.LPCWSTR),
                ("lpszOutput", wintypes.LPCWSTR),
                ("lpszDatatype", wintypes.LPCWSTR),
                ("fwType", wintypes.DWORD),
            ]

        info = DocInfo(ctypes.sizeof(DocInfo), "Во весь лист", output, None, 0)
        if gdi.StartDocW(dc, ctypes.byref(info)) <= 0:
            raise ConnectionError("драйвер не начал документ")
        finished = False
        try:
            repeats = 1 if job["chosen"] else copies
            for _copy in range(repeats):
                if gdi.StartPage(dc) <= 0:
                    raise ConnectionError("драйвер не начал страницу")
                drawn = gdi.StretchDIBits(
                    dc,
                    placement.dest_x,
                    placement.dest_y,
                    placement.dest_w,
                    placement.dest_h,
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
                    raise ConnectionError("драйвер не принял изображение")
                if gdi.EndPage(dc) <= 0:
                    raise ConnectionError("драйвер не закрыл страницу")
            finished = True
        finally:
            if finished:
                gdi.EndDoc(dc)
            else:
                gdi.AbortDoc(dc)
    finally:
        gdi.DeleteDC(dc)

    return compose_note(job["form"], job["chosen"], borderless, caps, job["ticket"], job["saved"])
