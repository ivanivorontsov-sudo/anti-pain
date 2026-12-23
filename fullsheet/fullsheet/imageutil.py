# SPDX-License-Identifier: AGPL-3.0-or-later
"""Кадрирование фото на лист: снимок закрывает бумагу, лишнее уходит за край."""

from __future__ import annotations

import math
from io import BytesIO

from PIL import Image, ImageDraw, ImageOps

from .papers import Geometry

PREVIEW_SIDE = 1200
MAX_EXTRA = 1.06


def open_image(data: bytes) -> Image.Image:
    with Image.open(BytesIO(data)) as incoming:
        incoming.load()
        oriented = ImageOps.exif_transpose(incoming)
    if oriented.mode == "RGB":
        return oriented
    if oriented.mode in ("RGBA", "LA") or (oriented.mode == "P" and "transparency" in oriented.info):
        rgba = oriented.convert("RGBA")
        base = Image.new("RGB", rgba.size, "white")
        base.paste(rgba, mask=rgba.getchannel("A"))
        return base
    return oriented.convert("RGB")


def _cover_scale(src_w: int, src_h: int, dst_w: int, dst_h: int, extra: float) -> float:
    return max(dst_w / src_w, dst_h / src_h) * extra


def _cover(image: Image.Image, width: int, height: int, extra: float = 1.0) -> Image.Image:
    scale = _cover_scale(image.width, image.height, width, height, extra)
    resized_w = max(width, math.ceil(image.width * scale))
    resized_h = max(height, math.ceil(image.height * scale))
    resized = image.resize((resized_w, resized_h), Image.Resampling.LANCZOS)
    left = max(0, (resized_w - width) // 2)
    top = max(0, (resized_h - height) // 2)
    return resized.crop((left, top, left + width, top + height))


def _paint_edges(canvas: Image.Image, photo: Image.Image, origin_x: int, origin_y: int) -> None:
    """Заполняет вылет за лист крайними пикселями снимка, без белой полосы."""
    photo_w, photo_h = photo.size
    canvas_w, canvas_h = canvas.size
    right = canvas_w - (origin_x + photo_w)
    bottom = canvas_h - (origin_y + photo_h)
    if origin_x > 0:
        column = photo.crop((0, 0, 1, photo_h)).resize((origin_x, photo_h), Image.Resampling.NEAREST)
        canvas.paste(column, (0, origin_y))
    if right > 0:
        column = photo.crop((photo_w - 1, 0, photo_w, photo_h)).resize(
            (right, photo_h), Image.Resampling.NEAREST
        )
        canvas.paste(column, (origin_x + photo_w, origin_y))

    def band(row_box: tuple[int, int, int, int], dest_y: int, dest_h: int) -> None:
        if dest_h <= 0:
            return
        row = photo.crop(row_box)
        wide = Image.new("RGB", (canvas_w, 1))
        wide.paste(row, (origin_x, 0))
        if origin_x > 0:
            wide.paste(row.crop((0, 0, 1, 1)).resize((origin_x, 1), Image.Resampling.NEAREST), (0, 0))
        if right > 0:
            wide.paste(
                row.crop((photo_w - 1, 0, photo_w, 1)).resize((right, 1), Image.Resampling.NEAREST),
                (origin_x + photo_w, 0),
            )
        canvas.paste(wide.resize((canvas_w, dest_h), Image.Resampling.NEAREST), (0, dest_y))

    band((0, 0, photo_w, 1), 0, origin_y)
    band((0, photo_h - 1, photo_w, photo_h), origin_y + photo_h, bottom)


def render_raster(image: Image.Image, geom: Geometry, expansion: str) -> Image.Image:
    """RGB-растр ровно размером области печати."""
    extra = MAX_EXTRA if expansion == "max" else 1.0
    if expansion == "min" and geom.borderless:
        photo = _cover(image, geom.paper.width_px, geom.paper.height_px)
        canvas = Image.new("RGB", (geom.printable_w, geom.printable_h))
        origin_x = geom.paper_origin_x
        origin_y = geom.paper_origin_y
        canvas.paste(photo, (origin_x, origin_y))
        _paint_edges(canvas, photo, origin_x, origin_y)
        return canvas
    return _cover(image, geom.printable_w, geom.printable_h, extra)


def page_image(raster: Image.Image, geom: Geometry) -> Image.Image:
    """Картинка для драйвера Windows: содержимое листа, без второй белой кромки."""
    if geom.borderless:
        return raster.crop(
            (
                geom.paper_origin_x,
                geom.paper_origin_y,
                geom.paper_origin_x + geom.paper.width_px,
                geom.paper_origin_y + geom.paper.height_px,
            )
        )
    return raster


def sheet_preview(raster: Image.Image, geom: Geometry, max_side: int = PREVIEW_SIDE) -> Image.Image:
    """Лист так, как он ляжет на стол: с белыми 3 мм, если поля включены."""
    if geom.borderless:
        view = raster.crop(
            (
                geom.paper_origin_x,
                geom.paper_origin_y,
                geom.paper_origin_x + geom.paper.width_px,
                geom.paper_origin_y + geom.paper.height_px,
            )
        )
    else:
        view = Image.new("RGB", (geom.paper.width_px, geom.paper.height_px), "white")
        view.paste(raster, (geom.left, geom.top))
    long_side = max(view.size)
    if long_side > max_side:
        factor = max_side / long_side
        view = view.resize(
            (max(1, round(view.width * factor)), max(1, round(view.height * factor))),
            Image.Resampling.LANCZOS,
        )
    return view


def _loss(src_w: int, src_h: int, geom: Geometry, expansion: str) -> float:
    if expansion == "min" and geom.borderless:
        dst_w, dst_h = geom.paper.width_px, geom.paper.height_px
        extra = 1.0
        window = (0.0, 0.0, float(dst_w), float(dst_h))
    else:
        dst_w, dst_h = geom.printable_w, geom.printable_h
        extra = MAX_EXTRA if expansion == "max" else 1.0
        window = (
            float(geom.paper_origin_x),
            float(geom.paper_origin_y),
            float(geom.paper_origin_x + geom.paper.width_px),
            float(geom.paper_origin_y + geom.paper.height_px),
        )
        if not geom.borderless:
            window = (0.0, 0.0, float(dst_w), float(dst_h))
    scale = _cover_scale(src_w, src_h, dst_w, dst_h, extra)
    placed_w = src_w * scale
    placed_h = src_h * scale
    left = (placed_w - dst_w) / 2
    top = (placed_h - dst_h) / 2
    x0, y0, x1, y1 = window
    visible_w = max(0.0, (min(placed_w, x1 + left) - max(0.0, x0 + left))) / scale
    visible_h = max(0.0, (min(placed_h, y1 + top) - max(0.0, y0 + top))) / scale
    fraction = (visible_w * visible_h) / (src_w * src_h)
    return max(0.0, min(1.0, 1.0 - fraction))


def orient(image: Image.Image, geom: Geometry, expansion: str, fit: str) -> tuple[Image.Image, bool]:
    """Автоповорот выбирает сторону, на которой за край уходит меньше кадра."""
    if fit == "file":
        return image, False
    upright = _loss(image.width, image.height, geom, expansion)
    turned = image.transpose(Image.Transpose.ROTATE_90)
    sideways = _loss(turned.width, turned.height, geom, expansion)
    if sideways + 0.002 < upright:
        return turned, True
    return image, False


def crop_outside(image: Image.Image, geom: Geometry, expansion: str) -> float:
    return _loss(image.width, image.height, geom, expansion)


def jpeg_bytes(image: Image.Image, quality: int = 86) -> bytes:
    buffer = BytesIO()
    image.save(buffer, format="JPEG", quality=quality, subsampling=0, optimize=True)
    return buffer.getvalue()


def raster_bytes(image: Image.Image) -> bytes:
    if image.mode != "RGB":
        image = image.convert("RGB")
    return image.tobytes()


def test_sheet(geom: Geometry) -> Image.Image:
    """Цветные полосы до края растра: на отпечатке сразу видно, осталась ли рамка."""
    width, height = geom.printable_w, geom.printable_h
    # Пробный лист рисуем в размере области печати, чтобы полосы дошли до края.
    # Для предпросмотра большой A4 уменьшаем, печать всё равно масштабирует cover.
    long_side = max(width, height)
    if long_side > 1600:
        factor = 1600 / long_side
        width = max(32, round(width * factor))
        height = max(32, round(height * factor))
    image = Image.new("RGB", (width, height), "white")
    draw = ImageDraw.Draw(image)
    band = max(8, round(min(width, height) * 0.06))
    draw.rectangle((0, 0, width, band), fill=(194, 65, 12))
    draw.rectangle((0, height - band, width, height), fill=(29, 78, 216))
    draw.rectangle((0, 0, band, height), fill=(21, 128, 61))
    draw.rectangle((width - band, 0, width, height), fill=(161, 98, 7))
    radius = min(width, height) // 10
    cx, cy = width // 2, height // 2
    draw.ellipse((cx - radius, cy - radius, cx + radius, cy + radius), outline=(20, 20, 20), width=max(2, band // 6))
    arm = radius + band
    draw.line((cx - arm, cy, cx + arm, cy), fill=(20, 20, 20), width=max(2, band // 8))
    draw.line((cx, cy - arm, cx, cy + arm), fill=(20, 20, 20), width=max(2, band // 8))
    return image
