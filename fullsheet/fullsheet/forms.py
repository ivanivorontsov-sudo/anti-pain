# SPDX-License-Identifier: AGPL-3.0-or-later
"""Подбор формата в драйвере Epson по имени листа.

В списке драйвера без полей — отдельное имя, например
«10 x 15 см (4 x 6 in) (Без полей)». Его и нужно выбрать в DEVMODE:
отдельного переключателя в открытой части DEVMODE нет.
"""

from __future__ import annotations

BORDERLESS_MARKERS = (
    "без полей",
    "borderless",
    "randlos",
    "sans marge",
    "sin margen",
    "senza marg",
    "フチなし",
)

# Короткие имена проверяются по границам слова, чтобы «A4» не цеплялось к «A40».
_SIZE_MARKERS = {
    "photo-10x15": ("10 x 15", "10×15", "4 x 6"),
    "photo-9x13": ("9 x 13", "9×13", "3,5 x 5", "3.5 x 5"),
    "wide-16x9": ("16:9", "16 : 9"),
    "postcard": ("100 x 148", "100×148"),
    "photo-13x18": ("13 x 18", "13×18", "5 x 7"),
    "a4": ("a4",),
    "a5": ("a5",),
    "a6": ("a6",),
    "letter": ("letter",),
}


def _has_marker(name: str, marker: str) -> bool:
    folded = " ".join(name.casefold().replace("×", "x").split())
    token = " ".join(marker.casefold().replace("×", "x").split())
    start = 0
    while True:
        index = folded.find(token, start)
        if index < 0:
            return False
        before = folded[index - 1] if index else " "
        after_at = index + len(token)
        after = folded[after_at] if after_at < len(folded) else " "
        if not before.isalnum() and not after.isalnum():
            return True
        start = index + 1


def is_borderless_name(name: str) -> bool:
    folded = name.casefold()
    return any(marker in folded for marker in BORDERLESS_MARKERS)


def choose_form(names: list[str], paper_id: str, borderless: bool) -> int | None:
    """Индекс формата драйвера. None, если такого размера в драйвере нет."""
    markers = _SIZE_MARKERS.get(paper_id)
    if not markers:
        return None
    best_index = None
    best_score = 0
    for index, name in enumerate(names):
        if not any(_has_marker(name, marker) for marker in markers):
            continue
        score = 10
        if borderless == is_borderless_name(name):
            score += 20
        elif borderless:
            score += 5
        if score > best_score:
            best_score = score
            best_index = index
    return best_index
