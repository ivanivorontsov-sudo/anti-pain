# SPDX-License-Identifier: AGPL-3.0-or-later
"""Сборка задания ESC/P-R для Epson L3260.

Принтер говорит на ESC/P-R. Открытый драйвер Epson (epson-inkjet-printer-escpr,
GPLv2) отдаёт RGB при 360 dpi и для печати без полей кладёт в команду setj
отрицательные поля: растр чуть больше листа и заходит за край. Здесь тот же
каркас задания, написанный заново.
"""

from __future__ import annotations

from datetime import datetime

from .papers import Geometry

# Байт узла в команде HD. Открытый драйвер всегда пишет 0x04, принтер
# принимает такой заголовок и с Windows.
_HOST = 0x04

_EXIT_PACKET = bytes(
    (
        0x00,
        0x00,
        0x00,
        0x1B,
        0x01,
        0x40,
        0x45,
        0x4A,
        0x4C,
        0x20,
        0x31,
        0x32,
        0x38,
        0x34,
        0x2E,
        0x34,
        0x0A,
        0x40,
        0x45,
        0x4A,
        0x4C,
        0x20,
        0x20,
        0x20,
        0x20,
        0x20,
        0x0A,
    )
)


def _u16(value: int) -> bytes:
    return (value & 0xFFFF).to_bytes(2, "big")


def _u32(value: int) -> bytes:
    return (value & 0xFFFFFFFF).to_bytes(4, "big")


def _len32(value: int) -> bytes:
    return (value & 0xFFFFFFFF).to_bytes(4, "little")


def _remote(name: bytes, data: bytes) -> bytes:
    return name + len(data).to_bytes(2, "little") + data


def _esc(klass: bytes, name: bytes, params: bytes = b"") -> bytes:
    return b"\x1b" + klass + _len32(len(params)) + name + params


def rle_rgb(row: bytes) -> tuple[bytes, bool]:
    """Сжатие строки RGB. Повтор пикселя кодируется счётчиком 0x80–0xFF.

    Если сжатая строка длиннее исходной, возвращаются сырые байты.
    """
    if len(row) % 3 != 0:
        raise ValueError("строка RGB должна делиться на 3")
    pixels = len(row) // 3
    if pixels == 0:
        return b"", True
    out = bytearray()
    src = 0
    while src < pixels:
        if src + 1 < pixels and row[src * 3 : src * 3 + 3] == row[(src + 1) * 3 : (src + 1) * 3 + 3]:
            repeat = 2
            while (
                src + repeat < pixels
                and repeat < 0x81
                and row[(src + repeat - 1) * 3 : (src + repeat - 1) * 3 + 3]
                == row[(src + repeat) * 3 : (src + repeat) * 3 + 3]
            ):
                repeat += 1
            if len(out) + 4 > pixels * 3:
                return row, False
            out.append((0xFF - repeat + 2) & 0xFF)
            out += row[src * 3 : src * 3 + 3]
            src += repeat
            continue

        repeat = 1
        while (
            src + repeat + 1 < pixels
            and repeat < 0x80
            and row[(src + repeat) * 3 : (src + repeat) * 3 + 3]
            != row[(src + repeat + 1) * 3 : (src + repeat + 1) * 3 + 3]
        ):
            repeat += 1
        size = repeat * 3
        if len(out) + 1 + size > pixels * 3:
            return row, False
        out.append(repeat - 1)
        out += row[src * 3 : src * 3 + size]
        src += repeat
    return bytes(out), True


def encode_row(row: bytes, y: int) -> bytes:
    packed, compressed = rle_rgb(row)
    body = _u16(0) + _u16(y) + bytes((1 if compressed else 0,)) + _u16(len(packed)) + packed
    return _esc(b"d", b"dsnd", body)


def _quality(media: int, quality: int) -> bytes:
    params = bytes(
        (
            media & 0xFF,
            quality & 0xFF,
            0,  # цвет
            0,  # яркость
            0,  # контраст
            0,  # насыщенность
            0,  # RGB, 24 бита
            0,
            0,  # палитра пустая
        )
    )
    return _esc(b"q", b"setq", params)


def _job(geom: Geometry) -> bytes:
    params = b"".join(
        (
            _u32(geom.paper.width_px),
            _u32(geom.paper.height_px),
            _u16(geom.top),
            _u16(geom.left),
            _u32(geom.printable_w),
            _u32(geom.printable_h),
            bytes((0, 0)),  # 360 dpi, двунаправленная печать
        )
    )
    return _esc(b"j", b"setj", params)


def _clock(when: datetime) -> bytes:
    data = bytes((0,)) + when.year.to_bytes(2, "big") + bytes(
        (when.month, when.day, when.hour, when.minute, when.second)
    )
    return _remote(b"TI", data)


def job_header(geom: Geometry, media: int, quality: int, when: datetime, page: int = 1) -> bytes:
    remote = b"".join(
        (
            _clock(when),
            _remote(b"JS", bytes(4)),
            _remote(b"JH", bytes(6) + b"ESCPRLib"),
            _remote(b"HD", bytes((0x00, 0x03, _HOST))),
            _remote(b"PP", bytes((0x00, 0x01, 0xFF))),  # лоток: авто
            _remote(b"US", bytes((0x00, 0x05, 0x00))),  # тихий режим выкл
            _remote(b"US", bytes((0x00, 0x08, 0x00))),
        )
    )
    return b"".join(
        (
            _EXIT_PACKET,
            b"\x1b@",
            b"\x1b(R\x08\x00\x00REMOTE1",
            remote,
            b"\x1b\x00\x00\x00",
            b"\x1b(R\x06\x00\x00ESCPR",
            _quality(media, quality),
            _esc(b"q", b"seti", bytes(10)),
            _job(geom),
            _esc(b"p", b"sttp"),
            _esc(b"p", b"setn", bytes((page & 0xFF,))),
        )
    )


def job_footer() -> bytes:
    return b"".join(
        (
            _esc(b"p", b"endp", bytes((0,))),
            _esc(b"j", b"endj"),
            b"\x1b@",
            b"\x1b(R\x08\x00\x00REMOTE1",
            _remote(b"JE", bytes((0,))),
            b"\x1b\x00\x00\x00",
        )
    )


def encode_job(
    raster: bytes,
    geom: Geometry,
    media: int,
    quality: int,
    when: datetime | None = None,
) -> bytes:
    """Собрать одностраничное задание из растра RGB шириной области печати."""
    width = geom.printable_w
    height = geom.printable_h
    row_bytes = width * 3
    if len(raster) != row_bytes * height:
        raise ValueError(
            f"растр {len(raster)} байт, ожидалось {row_bytes * height} ({width}×{height} RGB)"
        )
    if height > 0xFFFF:
        raise ValueError("слишком высокая страница для ESC/P-R")
    parts = [job_header(geom, media, quality, when or datetime.now())]
    for y in range(height):
        parts.append(encode_row(raster[y * row_bytes : (y + 1) * row_bytes], y))
    parts.append(job_footer())
    return b"".join(parts)
