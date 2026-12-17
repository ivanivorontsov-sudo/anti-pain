# SPDX-License-Identifier: AGPL-3.0-or-later
"""Куда класть снимок на странице драйвера Windows.

В GDI точка (0, 0) контекста принтера — это угол *области печати*, а не листа.
Лист начинается в (-PHYSICALOFFSETX, -PHYSICALOFFSETY) и имеет размер
PHYSICALWIDTH × PHYSICALHEIGHT; область печати — HORZRES × VERTRES.
Версия 1.0.1 растягивала снимок по HORZRES × VERTRES: на формате с полями
картинка сжималась внутрь непечатаемых 3 мм, и вокруг оставалась белая рамка.

Здесь снимок кладётся на объединение листа и области печати (у драйверов без
полей область бывает шире листа — это их вылет за край), с обрезкой по cover,
без искажения пропорций. То, что выходит за область печати, GDI отрезает сам.
"""

from __future__ import annotations

from dataclasses import dataclass

# Windows GetDeviceCaps
HORZRES = 8
VERTRES = 10
LOGPIXELSX = 88
LOGPIXELSY = 90
PHYSICALWIDTH = 110
PHYSICALHEIGHT = 111
PHYSICALOFFSETX = 112
PHYSICALOFFSETY = 113

# Допуск: полпикселя драйвера и округление при 300–1440 dpi.
BORDERLESS_TOLERANCE_MM = 0.3


@dataclass(frozen=True)
class DeviceCaps:
    """Геометрия страницы так, как её отдаёт драйвер (точки устройства)."""

    phys_w: int
    phys_h: int
    off_x: int
    off_y: int
    horz: int
    vert: int
    dpi_x: int
    dpi_y: int

    @classmethod
    def from_getter(cls, get) -> "DeviceCaps":
        horz = get(HORZRES)
        vert = get(VERTRES)
        phys_w = get(PHYSICALWIDTH) or horz
        phys_h = get(PHYSICALHEIGHT) or vert
        return cls(
            phys_w=phys_w,
            phys_h=phys_h,
            off_x=get(PHYSICALOFFSETX),
            off_y=get(PHYSICALOFFSETY),
            horz=horz,
            vert=vert,
            dpi_x=get(LOGPIXELSX) or 300,
            dpi_y=get(LOGPIXELSY) or 300,
        )

    def margins_px(self) -> tuple[int, int, int, int]:
        """Непечатаемые поля листа: слева, сверху, справа, снизу (не меньше 0)."""
        left = max(0, self.off_x)
        top = max(0, self.off_y)
        right = max(0, self.phys_w - self.off_x - self.horz)
        bottom = max(0, self.phys_h - self.off_y - self.vert)
        return left, top, right, bottom

    def margins_mm(self) -> tuple[float, float, float, float]:
        left, top, right, bottom = self.margins_px()
        return (
            left * 25.4 / self.dpi_x,
            top * 25.4 / self.dpi_y,
            right * 25.4 / self.dpi_x,
            bottom * 25.4 / self.dpi_y,
        )

    def is_borderless(self, tolerance_mm: float = BORDERLESS_TOLERANCE_MM) -> bool:
        return all(value <= tolerance_mm for value in self.margins_mm())


@dataclass(frozen=True)
class Placement:
    dest_x: int
    dest_y: int
    dest_w: int
    dest_h: int
    src_x: int
    src_y: int
    src_w: int
    src_h: int


def target_rect(caps: DeviceCaps) -> tuple[int, int, int, int]:
    """Объединение листа и области печати в координатах контекста: x, y, w, h."""
    paper_l, paper_t = -caps.off_x, -caps.off_y
    paper_r, paper_b = paper_l + caps.phys_w, paper_t + caps.phys_h
    left = min(paper_l, 0)
    top = min(paper_t, 0)
    right = max(paper_r, caps.horz)
    bottom = max(paper_b, caps.vert)
    return left, top, right - left, bottom - top


def place(caps: DeviceCaps, image_w: int, image_h: int) -> Placement:
    """Снимок закрывает весь лист без искажений; лишнее срезается поровну с краёв."""
    if image_w <= 0 or image_h <= 0:
        raise ValueError("пустое изображение")
    dest_x, dest_y, dest_w, dest_h = target_rect(caps)
    if dest_w <= 0 or dest_h <= 0:
        raise ValueError("драйвер отдал пустую страницу")
    # Сравнение пропорций без деления: image_w / image_h против dest_w / dest_h.
    if image_w * dest_h > dest_w * image_h:
        src_h = image_h
        src_w = max(1, round(image_h * dest_w / dest_h))
    else:
        src_w = image_w
        src_h = max(1, round(image_w * dest_h / dest_w))
    src_w = min(src_w, image_w)
    src_h = min(src_h, image_h)
    src_x = (image_w - src_w) // 2
    src_y = (image_h - src_h) // 2
    return Placement(dest_x, dest_y, dest_w, dest_h, src_x, src_y, src_w, src_h)


def describe_margins(caps: DeviceCaps) -> str:
    left, top, right, bottom = caps.margins_mm()

    def mm(value: float) -> str:
        return f"{value:.1f}".replace(".", ",")

    return f"слева {mm(left)}, сверху {mm(top)}, справа {mm(right)}, снизу {mm(bottom)} мм"
