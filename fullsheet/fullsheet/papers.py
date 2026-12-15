# SPDX-License-Identifier: AGPL-3.0-or-later
"""Форматы листа L3260 и геометрия печати без полей.

Размеры в пикселях — при 360 dpi. Столько же точек ждёт ESC/P-R у этого
механизма: принтер сам растрирует фото, а компьютер отдаёт RGB.
Вылет за край (36 / 42 / 36 / 70 точек) — тот же, которым открытый драйвер
Epson заполняет поля на форматах без рамки.
"""

from __future__ import annotations

from dataclasses import dataclass

DPI = 360

# 42 точки при 360 dpi = 2,96 мм, паспортные ~3 мм с полями.
BORDER_PX = 42

# Отрицательное значение: растр начинается до физического края листа.
BLEED_LEFT = -36
BLEED_TOP = -42
BLEED_RIGHT = -36
BLEED_BOTTOM = -70


@dataclass(frozen=True)
class Paper:
    id: str
    title: str
    detail: str
    media_id: int
    width_px: int
    height_px: int
    official_borderless: bool
    width_mm: float
    height_mm: float

    def geometry(self, borderless: bool) -> "Geometry":
        if borderless:
            left, top, right, bottom = (
                BLEED_LEFT,
                BLEED_TOP,
                BLEED_RIGHT,
                BLEED_BOTTOM,
            )
        else:
            left = top = right = bottom = BORDER_PX
        printable_w = self.width_px - left - right
        printable_h = self.height_px - top - bottom
        if printable_w <= 0 or printable_h <= 0:
            raise ValueError(f"пустая область печати для {self.id}")
        return Geometry(
            paper=self,
            borderless=borderless,
            left=left,
            top=top,
            right=right,
            bottom=bottom,
            printable_w=printable_w,
            printable_h=printable_h,
        )

    def to_dict(self) -> dict:
        return {
            "id": self.id,
            "title": self.title,
            "detail": self.detail,
            "officialBorderless": self.official_borderless,
            "widthMm": self.width_mm,
            "heightMm": self.height_mm,
        }


@dataclass(frozen=True)
class Geometry:
    paper: Paper
    borderless: bool
    left: int
    top: int
    right: int
    bottom: int
    printable_w: int
    printable_h: int

    @property
    def paper_origin_x(self) -> int:
        """Левый край листа внутри растра. При без полей растр шире листа."""
        return -self.left

    @property
    def paper_origin_y(self) -> int:
        return -self.top


def _paper(**kwargs) -> Paper:
    return Paper(**kwargs)


PAPERS: dict[str, Paper] = {
    paper.id: paper
    for paper in (
        _paper(
            id="photo-10x15",
            title="10×15 см",
            detail="4×6 дюйма · без полей",
            media_id=0x0A,
            width_px=1440,
            height_px=2160,
            official_borderless=True,
            width_mm=101.6,
            height_mm=152.4,
        ),
        _paper(
            id="photo-9x13",
            title="9×13 см",
            detail="3,5×5 дюйма · без полей",
            media_id=0x0F,
            width_px=1261,
            height_px=1800,
            official_borderless=True,
            width_mm=89.0,
            height_mm=127.0,
        ),
        _paper(
            id="wide-16x9",
            title="16:9",
            detail="102×181 мм · без полей",
            media_id=0x2B,
            width_px=1440,
            height_px=2560,
            official_borderless=True,
            width_mm=101.6,
            height_mm=180.6,
        ),
        _paper(
            id="postcard",
            title="Открытка",
            detail="100×148 мм · без полей",
            media_id=0x10,
            width_px=1417,
            height_px=2098,
            official_borderless=True,
            width_mm=100.0,
            height_mm=148.0,
        ),
        _paper(
            id="photo-13x18",
            title="13×18 см",
            detail="5×7 дюймов · без полей экспериментально",
            media_id=0x1C,
            width_px=1800,
            height_px=2522,
            official_borderless=False,
            width_mm=127.0,
            height_mm=177.8,
        ),
        _paper(
            id="a4",
            title="A4",
            detail="210×297 мм · без полей экспериментально",
            media_id=0x00,
            width_px=2976,
            height_px=4209,
            official_borderless=False,
            width_mm=210.0,
            height_mm=297.0,
        ),
        _paper(
            id="a5",
            title="A5",
            detail="148×210 мм · без полей экспериментально",
            media_id=0x03,
            width_px=2098,
            height_px=2976,
            official_borderless=False,
            width_mm=148.0,
            height_mm=210.0,
        ),
        _paper(
            id="a6",
            title="A6",
            detail="105×148 мм · без полей экспериментально",
            media_id=0x04,
            width_px=1488,
            height_px=2098,
            official_borderless=False,
            width_mm=105.0,
            height_mm=148.0,
        ),
        _paper(
            id="letter",
            title="Letter",
            detail="216×279 мм · без полей экспериментально",
            media_id=0x01,
            width_px=3060,
            height_px=3960,
            official_borderless=False,
            width_mm=215.9,
            height_mm=279.4,
        ),
    )
}

DEFAULT_PAPER = "photo-10x15"

# Коды типа бумаги из ESC/P-R. Качество — отдельный байт: 0 черновик, 1 обычно, 2 фото.
MEDIA_TYPES: dict[str, dict] = {
    "glossy": {"id": 0x0B, "title": "Глянцевая Premium"},
    "semigloss": {"id": 0x0C, "title": "Полуглянец"},
    "ultra": {"id": 0x26, "title": "Ультраглянец"},
    "photo": {"id": 0x34, "title": "Глянцевая фото"},
    "matte": {"id": 0x05, "title": "Матовая"},
    "plain": {"id": 0x00, "title": "Обычная"},
}

QUALITIES: dict[str, dict] = {
    "high": {"byte": 2, "title": "Фото"},
    "standard": {"byte": 1, "title": "Обычное"},
    "draft": {"byte": 0, "title": "Черновик"},
}

EXPANSIONS = ("min", "driver", "max")
FITS = ("auto", "file")


def get_paper(paper_id: str) -> Paper:
    try:
        return PAPERS[paper_id]
    except KeyError as exc:
        known = ", ".join(PAPERS)
        raise ValueError(f"неизвестный формат «{paper_id}». Доступны: {known}") from exc


def media_id(name: str) -> int:
    try:
        return MEDIA_TYPES[name]["id"]
    except KeyError as exc:
        raise ValueError(f"неизвестный тип бумаги «{name}»") from exc


def quality_byte(name: str) -> int:
    try:
        return QUALITIES[name]["byte"]
    except KeyError as exc:
        raise ValueError(f"неизвестное качество «{name}»") from exc
