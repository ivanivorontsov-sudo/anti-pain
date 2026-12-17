# SPDX-License-Identifier: AGPL-3.0-or-later
"""Общая логика окна: план листа, предпросмотр и печать. Без HTTP и без браузера."""

from __future__ import annotations

from . import transport, winprint
from .imageutil import crop_outside, orient, page_image, raster_bytes, render_raster, sheet_preview
from .papers import (
    DEFAULT_PAPER,
    EXPANSIONS,
    FITS,
    Geometry,
    Paper,
    get_paper,
    media_id,
    quality_byte,
)

OFFICIAL_NOTE = (
    "Снимок увеличен за край листа. Белой рамки на бумаге не будет, края кадра чуть обрежутся."
)
BORDER_NOTE = (
    "Снимок закрывает всю область печати. По краю остаётся около 3 мм: "
    "на этом формате механизм L3260 столько не запечатывает."
)
EXPERIMENTAL_NOTE = (
    "Epson гарантирует печать без полей на 10×15, 9×13, 16:9 и открытке 100×148. "
    "На этом формате та же команда экспериментальная: у края может остаться тонкая полоса или смаз."
)


def make_settings(
    paper_id: str = DEFAULT_PAPER,
    borderless: bool = True,
    expansion: str = "driver",
    fit: str = "auto",
) -> dict:
    paper = get_paper(paper_id or DEFAULT_PAPER)
    if expansion not in EXPANSIONS:
        raise ValueError("неизвестный вылет за край")
    if fit not in FITS:
        raise ValueError("неизвестная ориентация")
    return {
        "paper": paper,
        "borderless": bool(borderless),
        "expansion": expansion,
        "fit": fit,
        "geometry": paper.geometry(bool(borderless)),
    }


def _mm(value: float) -> str:
    text = f"{value:.1f}".rstrip("0").rstrip(".")
    return text.replace(".", ",")


def describe(image, settings: dict, rotated: bool) -> dict:
    geom = settings["geometry"]
    paper = settings["paper"]
    outside = round(crop_outside(image, geom, settings["expansion"]) * 100)
    if settings["borderless"] and not paper.official_borderless:
        note = EXPERIMENTAL_NOTE
        warning = True
    elif settings["borderless"]:
        note = OFFICIAL_NOTE
        warning = False
    else:
        note = BORDER_NOTE
        warning = False
    return {
        "paper": paper.id,
        "title": paper.title,
        "sheet": f"{_mm(paper.width_mm)}×{_mm(paper.height_mm)} мм",
        "borderless": settings["borderless"],
        "official": paper.official_borderless,
        "warning": warning,
        "note": note,
        "cropPercent": outside,
        "rotated": rotated,
        "filename": "",
    }


def prepare(image, settings: dict):
    return orient(image, settings["geometry"], settings["expansion"], settings["fit"])


def scale_geometry(geom: Geometry, max_side: int) -> Geometry:
    long_side = max(geom.paper.width_px, geom.paper.height_px)
    if long_side <= max_side:
        return geom
    factor = max_side / long_side

    def scaled(value: int) -> int:
        return int(round(value * factor))

    paper = Paper(
        id=geom.paper.id,
        title=geom.paper.title,
        detail=geom.paper.detail,
        media_id=geom.paper.media_id,
        width_px=max(1, scaled(geom.paper.width_px)),
        height_px=max(1, scaled(geom.paper.height_px)),
        official_borderless=geom.paper.official_borderless,
        width_mm=geom.paper.width_mm,
        height_mm=geom.paper.height_mm,
    )
    left, top, right, bottom = scaled(geom.left), scaled(geom.top), scaled(geom.right), scaled(geom.bottom)
    printable_w = paper.width_px - left - right
    printable_h = paper.height_px - top - bottom
    if printable_w < 1 or printable_h < 1:
        return geom
    return Geometry(
        paper=paper,
        borderless=geom.borderless,
        left=left,
        top=top,
        right=right,
        bottom=bottom,
        printable_w=printable_w,
        printable_h=printable_h,
    )


def preview(image, settings: dict, max_side: int = 1200):
    """Лист, каким он ляжет на стол. image — уже повернутый prepare()."""
    small = scale_geometry(settings["geometry"], max_side)
    raster = render_raster(image, small, settings["expansion"])
    return sheet_preview(raster, small, max_side)


def run_print(
    image,
    settings: dict,
    target: transport.Target,
    media: str = "glossy",
    quality: str = "high",
    copies: int = 1,
) -> dict:
    """Печать уже повернутого снимка. Очередь Windows — через драйвер, адрес — ESC/P-R."""
    copies = int(copies)
    if copies < 1 or copies > 20:
        raise ValueError("число копий от 1 до 20")
    info = describe(image, settings, False)
    raster = render_raster(image, settings["geometry"], settings["expansion"])
    if target.kind == "windows":
        bitmap = page_image(raster, settings["geometry"])
        note = winprint.print_via_driver(
            target.name,
            bitmap,
            settings["paper"].id,
            settings["borderless"],
            copies,
        )
        return {
            "ok": True,
            "bytes": 0,
            "copies": copies,
            "target": target.label(),
            "via": "driver",
            "note": note,
            "cropPercent": info["cropPercent"],
        }
    from .escpr import encode_job

    payload = encode_job(
        raster_bytes(raster),
        settings["geometry"],
        media_id(media),
        quality_byte(quality),
    )
    for _copy in range(copies):
        transport.transmit(target, payload)
    return {
        "ok": True,
        "bytes": len(payload),
        "copies": copies,
        "target": target.label(),
        "via": "escpr",
        "note": info["note"] + " Если на экране принтера вопрос о бумаге, нажмите OK.",
        "cropPercent": info["cropPercent"],
    }
