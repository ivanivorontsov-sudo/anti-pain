# SPDX-License-Identifier: AGPL-3.0-or-later
"""Окно «Во весь лист» на tkinter — без браузера и без локального веб-сервера.

Печать идёт напрямую: очередь Windows — через GDI и драйвер принтера,
адрес Wi‑Fi — языком ESC/P-R на порт 9100. Тяжёлая работа (поиск принтеров,
предпросмотр, печать) — в фоновых потоках, окно не подвисает.
"""

from __future__ import annotations

import base64
import json
import os
import queue
import sys
import threading
from io import BytesIO
from pathlib import Path

from . import discover, transport, winprint
from .imageutil import open_image, test_sheet
from .jobs import describe, make_settings, prepare, preview, run_print
from .papers import DEFAULT_PAPER, MEDIA_TYPES, PAPERS, QUALITIES

EXPANSION_TITLES = {
    "min": "Меньше обрезки",
    "driver": "Как у Epson",
    "max": "Сильнее за край",
}
FIT_TITLES = {"auto": "Авто (по листу)", "file": "Как в файле"}
FILETYPES = [
    ("Изображения", "*.jpg *.jpeg *.png *.webp *.tif *.tiff *.bmp *.gif *.heic"),
    ("Все файлы", "*.*"),
]
MAX_FILE = 50 * 1024 * 1024
PREVIEW_SIDE = 900


def _config_path() -> Path:
    root = os.environ.get("APPDATA") or os.path.join(os.path.expanduser("~"), ".config")
    return Path(root) / "VoVesList" / "settings.json"


def load_config() -> dict:
    try:
        data = json.loads(_config_path().read_text("utf-8"))
        return data if isinstance(data, dict) else {}
    except (OSError, ValueError):
        return {}


def save_config(data: dict) -> None:
    try:
        path = _config_path()
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(data, ensure_ascii=False, indent=1), "utf-8")
    except OSError:
        pass


def printer_choice(printers: list[dict], label: str, address: str) -> transport.Target:
    """Куда печатать: введённый IP важнее списка; иначе выбранный пункт списка."""
    address = (address or "").strip()
    if address:
        host, port = address, 9100
        if address.count(":") == 1:
            left, right = address.rsplit(":", 1)
            if right.isdigit():
                host, port = left, int(right)
        return transport.parse_target({"kind": "tcp", "host": host, "port": port})
    for item in printers:
        if item.get("label") == label:
            return transport.parse_target(item)
    raise ValueError("выберите принтер в списке или впишите IP принтера")


def png_base64(image) -> str:
    buffer = BytesIO()
    image.save(buffer, format="PNG", optimize=False, compress_level=1)
    return base64.b64encode(buffer.getvalue()).decode("ascii")


def _dpi_aware() -> None:
    if sys.platform != "win32":
        return
    try:
        import ctypes

        ctypes.windll.shcore.SetProcessDpiAwareness(1)
    except (AttributeError, OSError):
        pass


class App:
    def __init__(self, root, initial: str | None = None) -> None:
        import tkinter as tk
        from tkinter import ttk

        self.tk = tk
        self.ttk = ttk
        self.root = root
        self.events: queue.Queue = queue.Queue()
        self.config = load_config()
        self.image = None
        self.filename = ""
        self.printers: list[dict] = []
        self.preview_token = 0
        self.preview_job = None
        self.photo = None
        self.busy = False

        root.title("Во весь лист — печать фото без полей")
        root.minsize(900, 600)
        root.geometry("1080x720")

        outer = ttk.Frame(root, padding=10)
        outer.pack(fill="both", expand=True)
        outer.columnconfigure(0, weight=1)
        outer.rowconfigure(0, weight=1)

        self.canvas = tk.Canvas(outer, background="#e9e6df", highlightthickness=0)
        self.canvas.grid(row=0, column=0, sticky="nsew", padx=(0, 10))
        self.canvas.bind("<Configure>", lambda _e: self._draw())

        side = ttk.Frame(outer, width=330)
        side.grid(row=0, column=1, sticky="ns")
        side.columnconfigure(1, weight=1)
        row = 0

        def label(text):
            ttk.Label(side, text=text).grid(row=row, column=0, sticky="w", pady=3, padx=(0, 6))

        buttons = ttk.Frame(side)
        buttons.grid(row=row, column=0, columnspan=2, sticky="ew", pady=(0, 6))
        ttk.Button(buttons, text="Открыть фото…", command=self.open_dialog).pack(side="left", expand=True, fill="x")
        ttk.Button(buttons, text="Пробный лист", command=self.load_test_sheet).pack(
            side="left", expand=True, fill="x", padx=(6, 0)
        )
        row += 1
        self.file_var = tk.StringVar(value="Фото не выбрано")
        ttk.Label(side, textvariable=self.file_var, foreground="#555", wraplength=320).grid(
            row=row, column=0, columnspan=2, sticky="w", pady=(0, 8)
        )
        row += 1

        self.paper_titles = {f"{p.title} · {p.detail}": p.id for p in PAPERS.values()}
        label("Лист")
        self.paper_var = tk.StringVar(value=self._title_for(self.config.get("paper", DEFAULT_PAPER)))
        paper_box = ttk.Combobox(side, textvariable=self.paper_var, values=list(self.paper_titles),
                                 state="readonly", width=34)
        paper_box.grid(row=row, column=1, sticky="ew")
        paper_box.bind("<<ComboboxSelected>>", lambda _e: self.schedule_preview())
        row += 1

        self.borderless_var = tk.BooleanVar(value=self.config.get("borderless", True))
        ttk.Checkbutton(side, text="Без полей (снимок до края листа)", variable=self.borderless_var,
                        command=self.schedule_preview).grid(row=row, column=0, columnspan=2, sticky="w", pady=3)
        row += 1

        label("Вылет за край")
        self.expansion_var = tk.StringVar(value=EXPANSION_TITLES[self.config.get("expansion", "driver")])
        box = ttk.Combobox(side, textvariable=self.expansion_var, values=list(EXPANSION_TITLES.values()),
                           state="readonly")
        box.grid(row=row, column=1, sticky="ew")
        box.bind("<<ComboboxSelected>>", lambda _e: self.schedule_preview())
        row += 1

        label("Ориентация")
        self.fit_var = tk.StringVar(value=FIT_TITLES["auto"])
        box = ttk.Combobox(side, textvariable=self.fit_var, values=list(FIT_TITLES.values()), state="readonly")
        box.grid(row=row, column=1, sticky="ew")
        box.bind("<<ComboboxSelected>>", lambda _e: self.schedule_preview())
        row += 1

        ttk.Separator(side).grid(row=row, column=0, columnspan=2, sticky="ew", pady=8)
        row += 1

        label("Принтер")
        printer_row = ttk.Frame(side)
        printer_row.grid(row=row, column=1, sticky="ew")
        self.printer_var = tk.StringVar(value=self.config.get("printer", ""))
        self.printer_box = ttk.Combobox(printer_row, textvariable=self.printer_var, state="readonly", width=26)
        self.printer_box.pack(side="left", fill="x", expand=True)
        self.printer_box.bind("<<ComboboxSelected>>", lambda _e: self._printer_changed())
        ttk.Button(printer_row, text="⟳", width=3, command=lambda: self.find_printers(True)).pack(
            side="left", padx=(4, 0)
        )
        row += 1
        label("или IP (Wi‑Fi)")
        self.address_var = tk.StringVar(value=self.config.get("address", ""))
        entry = ttk.Entry(side, textvariable=self.address_var)
        entry.grid(row=row, column=1, sticky="ew")
        entry.bind("<KeyRelease>", lambda _e: self._printer_changed())
        row += 1

        label("Бумага")
        self.media_titles = {v["title"]: k for k, v in MEDIA_TYPES.items()}
        self.media_var = tk.StringVar(value=MEDIA_TYPES[self.config.get("media", "glossy")]["title"])
        ttk.Combobox(side, textvariable=self.media_var, values=list(self.media_titles), state="readonly").grid(
            row=row, column=1, sticky="ew"
        )
        row += 1
        label("Качество")
        self.quality_titles = {v["title"]: k for k, v in QUALITIES.items()}
        self.quality_var = tk.StringVar(value=QUALITIES[self.config.get("quality", "high")]["title"])
        ttk.Combobox(side, textvariable=self.quality_var, values=list(self.quality_titles),
                     state="readonly").grid(row=row, column=1, sticky="ew")
        row += 1
        label("Копий")
        self.copies_var = tk.IntVar(value=1)
        ttk.Spinbox(side, from_=1, to=20, textvariable=self.copies_var, width=5).grid(row=row, column=1, sticky="w")
        row += 1

        driver_row = ttk.Frame(side)
        driver_row.grid(row=row, column=0, columnspan=2, sticky="ew", pady=(10, 0))
        self.driver_button = ttk.Button(driver_row, text="Настройки драйвера…", command=self.driver_settings)
        self.driver_button.pack(side="left", expand=True, fill="x")
        self.check_button = ttk.Button(driver_row, text="Проверить поля", command=self.check_margins)
        self.check_button.pack(side="left", expand=True, fill="x", padx=(6, 0))
        row += 1
        self.print_button = ttk.Button(side, text="Печатать", command=self.print_now)
        self.print_button.grid(row=row, column=0, columnspan=2, sticky="ew", pady=(6, 6), ipady=6)
        row += 1

        self.status = tk.Text(side, height=11, width=40, wrap="word", relief="flat",
                              background=root.cget("background"), font=("Segoe UI", 9))
        self.status.grid(row=row, column=0, columnspan=2, sticky="nsew")
        side.rowconfigure(row, weight=1)
        self.set_status("Откройте фото или напечатайте пробный лист. Поиск принтеров…")

        root.bind("<Control-o>", lambda _e: self.open_dialog())
        root.bind("<Control-p>", lambda _e: self.print_now())
        root.protocol("WM_DELETE_WINDOW", self.close)
        root.after(100, self._pump)
        self._printer_changed()
        self.find_printers(False)
        if initial:
            self.load_file(initial)

    # ---------- состояние ----------
    def _title_for(self, paper_id: str) -> str:
        for title, pid in getattr(self, "paper_titles", {}).items():
            if pid == paper_id:
                return title
        paper = PAPERS.get(paper_id) or PAPERS[DEFAULT_PAPER]
        return f"{paper.title} · {paper.detail}"

    def settings(self) -> dict:
        expansion = {v: k for k, v in EXPANSION_TITLES.items()}[self.expansion_var.get()]
        fit = {v: k for k, v in FIT_TITLES.items()}[self.fit_var.get()]
        return make_settings(self.paper_titles.get(self.paper_var.get(), DEFAULT_PAPER),
                             self.borderless_var.get(), expansion, fit)

    def remember(self) -> None:
        settings = self.settings()
        self.config.update(
            {
                "paper": settings["paper"].id,
                "borderless": settings["borderless"],
                "expansion": settings["expansion"],
                "printer": self.printer_var.get(),
                "address": self.address_var.get().strip(),
                "media": self.media_titles.get(self.media_var.get(), "glossy"),
                "quality": self.quality_titles.get(self.quality_var.get(), "high"),
            }
        )
        save_config(self.config)

    def set_status(self, text: str) -> None:
        self.status.configure(state="normal")
        self.status.delete("1.0", "end")
        self.status.insert("1.0", text)
        self.status.configure(state="disabled")

    def _printer_changed(self) -> None:
        is_queue = False
        if not self.address_var.get().strip():
            for item in self.printers:
                if item.get("label") == self.printer_var.get():
                    is_queue = item.get("kind") == "windows"
        for button in (self.driver_button, self.check_button):
            button.state(["!disabled"] if is_queue else ["disabled"])

    # ---------- фоновые задачи ----------
    def _spawn(self, kind: str, work) -> None:
        def run():
            try:
                self.events.put((kind, True, work()))
            except Exception as exc:  # noqa: BLE001 — показываем человеку любую ошибку
                self.events.put((kind, False, exc))

        threading.Thread(target=run, daemon=True).start()

    def _pump(self) -> None:
        try:
            while True:
                kind, ok, value = self.events.get_nowait()
                getattr(self, f"_on_{kind}")(ok, value)
        except queue.Empty:
            pass
        self.root.after(100, self._pump)

    def find_printers(self, force: bool) -> None:
        self._spawn("printers", lambda: discover.list_printers(scan=True, force=force))

    def _on_printers(self, ok: bool, value) -> None:
        if not ok:
            self.set_status(f"Принтеры не найдены: {value}")
            return
        self.printers = value
        labels = [item["label"] for item in value]
        self.printer_box.configure(values=labels)
        if self.printer_var.get() not in labels:
            self.printer_var.set(labels[0] if labels else "")
        self._printer_changed()
        if not labels:
            self.set_status("Принтеры не видны. Впишите IP L3260 (его печатает чек сети на принтере).")

    # ---------- фото и предпросмотр ----------
    def open_dialog(self) -> None:
        from tkinter import filedialog

        path = filedialog.askopenfilename(title="Фото для печати", filetypes=FILETYPES)
        if path:
            self.load_file(path)

    def load_file(self, path: str) -> None:
        try:
            if os.path.getsize(path) > MAX_FILE:
                raise ValueError("нужен файл изображения до 50 МБ")
            with open(path, "rb") as handle:
                image = open_image(handle.read())
        except Exception as exc:  # noqa: BLE001
            self.set_status(f"Не открылось: {exc}")
            return
        self.image = image
        self.filename = Path(path).name
        self.file_var.set(f"{self.filename} · {image.width}×{image.height}")
        self.schedule_preview()

    def load_test_sheet(self) -> None:
        self.image = test_sheet(self.settings()["geometry"])
        self.filename = "пробный лист"
        self.file_var.set("Пробный лист: цветные полосы до края — сразу видно, осталась ли рамка")
        self.schedule_preview()

    def schedule_preview(self) -> None:
        if self.preview_job is not None:
            self.root.after_cancel(self.preview_job)
        self.preview_job = self.root.after(120, self._start_preview)

    def _start_preview(self) -> None:
        self.preview_job = None
        if self.image is None:
            return
        self.preview_token += 1
        token = self.preview_token
        image = self.image
        settings = self.settings()

        def work():
            oriented, rotated = prepare(image, settings)
            info = describe(oriented, settings, rotated)
            return token, png_base64(preview(oriented, settings, PREVIEW_SIDE)), info

        self._spawn("preview", work)

    def _on_preview(self, ok: bool, value) -> None:
        if not ok:
            self.set_status(f"Предпросмотр не получился: {value}")
            return
        token, data, info = value
        if token != self.preview_token:
            return
        self.photo_source = self.tk.PhotoImage(data=data)
        self._draw()
        lines = [info["note"]]
        if info["cropPercent"]:
            lines.append(f"За край уйдёт около {info['cropPercent']} % кадра.")
        if info["rotated"]:
            lines.append("Снимок повёрнут, чтобы лечь на лист.")
        self.set_status("\n".join(lines))

    def _draw(self) -> None:
        self.canvas.delete("all")
        source = getattr(self, "photo_source", None)
        width = max(1, self.canvas.winfo_width())
        height = max(1, self.canvas.winfo_height())
        if source is None:
            self.canvas.create_text(width // 2, height // 2, fill="#777",
                                    text="Откройте фото (Ctrl+O)\nили напечатайте пробный лист", justify="center")
            return
        factor = max(source.width() / (width - 40), source.height() / (height - 40), 1)
        shown = source
        if factor > 1:
            step = int(factor) + (0 if factor == int(factor) else 1)
            shown = source.subsample(step, step)
        self.photo = shown
        x = width // 2
        y = height // 2
        w, h = shown.width(), shown.height()
        self.canvas.create_rectangle(x - w // 2 + 4, y - h // 2 + 4, x + w // 2 + 4, y + h // 2 + 4,
                                     fill="#bdb8ad", outline="")
        self.canvas.create_image(x, y, image=shown)
        self.canvas.create_rectangle(x - w // 2, y - h // 2, x + w // 2, y + h // 2, outline="#999")

    # ---------- печать ----------
    def driver_settings(self) -> None:
        name = self.printer_var.get()
        try:
            hwnd = int(self.root.wm_frame(), 16)
        except (ValueError, self.tk.TclError):
            hwnd = 0
        try:
            if winprint.driver_settings_dialog(name, hwnd):
                self.set_status(
                    f"Настройки драйвера для «{name}» сохранены и будут браться при каждой печати. "
                    "Если там включён флажок «Без полей», драйвер напечатает до края."
                )
        except ConnectionError as exc:
            self.set_status(str(exc))

    def check_margins(self) -> None:
        """Спрашивает драйвер, какие поля он оставит на этом листе, ничего не печатая."""
        name = self.printer_var.get()
        settings = self.settings()
        self.set_status(f"Спрашиваю драйвер «{name}»…")
        self._spawn(
            "checked",
            lambda: winprint.driver_page_info(name, settings["paper"].id, settings["borderless"]),
        )

    def _on_checked(self, ok: bool, value) -> None:
        if not ok:
            self.set_status(f"Проверка не удалась: {value}")
            return
        self.set_status("Проверка без печати.\n\n" + value["note"])

    def print_now(self) -> None:
        if self.busy:
            return
        if self.image is None:
            self.set_status("Сначала откройте фото или пробный лист.")
            return
        try:
            target = printer_choice(self.printers, self.printer_var.get(), self.address_var.get())
            settings = self.settings()
            copies = int(self.copies_var.get())
        except (ValueError, self.tk.TclError) as exc:
            self.set_status(str(exc))
            return
        self.remember()
        media = self.media_titles.get(self.media_var.get(), "glossy")
        quality = self.quality_titles.get(self.quality_var.get(), "high")
        image = self.image
        self.busy = True
        self.print_button.state(["disabled"])
        self.set_status(f"Печатаю на {target.label()}…")

        def work():
            oriented, _rotated = prepare(image, settings)
            return run_print(oriented, settings, target, media, quality, copies)

        self._spawn("printed", work)

    def _on_printed(self, ok: bool, value) -> None:
        self.busy = False
        self.print_button.state(["!disabled"])
        if not ok:
            self.set_status(f"Не напечаталось: {value}")
            return
        how = "через драйвер Windows" if value["via"] == "driver" else f"ESC/P-R, {value['bytes']} байт"
        self.set_status(f"Отправлено на {value['target']} ({how}), копий: {value['copies']}.\n\n{value['note']}")

    def close(self) -> None:
        try:
            self.remember()
        except Exception:  # noqa: BLE001
            pass
        self.root.destroy()


def available() -> bool:
    import importlib.util

    return importlib.util.find_spec("tkinter") is not None


def main(argv: list[str] | None = None) -> int:
    argv = list(sys.argv[1:] if argv is None else argv)
    _dpi_aware()
    import tkinter as tk

    root = tk.Tk()
    initial = next((arg for arg in argv if not arg.startswith("-") and os.path.isfile(arg)), None)
    App(root, initial)
    root.mainloop()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
