# SPDX-License-Identifier: AGPL-3.0-or-later
"""Локальное окно печати. Слушает только 127.0.0.1."""

from __future__ import annotations

import json
import mimetypes
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

from . import discover, transport
from .imageutil import jpeg_bytes, open_image, render_raster, sheet_preview, test_sheet
from .jobs import describe, make_settings, prepare, run_print, scale_geometry
from .papers import DEFAULT_PAPER, MEDIA_TYPES, PAPERS, QUALITIES

STATIC = Path(__file__).resolve().parent / "static"
MAX_UPLOAD = 50 * 1024 * 1024


class Studio:
    def __init__(self) -> None:
        self._lock = threading.Lock()
        self.image = None
        self.filename = ""
        self.test = False
        self.token = 0

    def set_image(self, image, filename: str, test: bool) -> int:
        with self._lock:
            self.image = image
            self.filename = filename
            self.test = test
            self.token += 1
            return self.token

    def snapshot(self):
        with self._lock:
            if self.image is None:
                return None
            return self.image.copy(), self.filename, self.test, self.token


def _settings(query: dict) -> dict:
    return make_settings(
        (query.get("paper") or [DEFAULT_PAPER])[0],
        (query.get("borderless") or ["1"])[0] not in ("0", "false", "off"),
        (query.get("expansion") or ["driver"])[0],
        (query.get("fit") or ["auto"])[0],
    )


class Handler(BaseHTTPRequestHandler):
    app: Studio = None  # type: ignore[assignment]
    server_version = "FullSheet/1.0"

    def __init__(self, request, client_address, server, app: Studio):
        self.app = app
        super().__init__(request, client_address, server)

    def log_message(self, fmt: str, *args) -> None:
        return

    def do_GET(self) -> None:
        parsed = urlparse(self.path)
        if parsed.path in ("/", "/index.html"):
            self._file(STATIC / "index.html", "text/html; charset=utf-8")
            return
        if parsed.path.startswith("/static/"):
            name = parsed.path.removeprefix("/static/")
            if "/" in name or name.startswith("."):
                self._error(404, "нет такого файла")
                return
            path = STATIC / name
            media = mimetypes.guess_type(name)[0] or "application/octet-stream"
            self._file(path, media)
            return
        if parsed.path == "/favicon.ico":
            self.send_response(204)
            self.end_headers()
            return
        query = parse_qs(parsed.query)
        try:
            if parsed.path == "/api/meta":
                self._json(self._meta())
                return
            if parsed.path == "/api/printers":
                scan = (query.get("scan") or ["1"])[0] not in ("0", "false")
                self._json({"printers": discover.list_printers(scan=scan)})
                return
            if parsed.path == "/api/plan":
                self._plan(query)
                return
            if parsed.path == "/api/preview.jpg":
                self._preview(query)
                return
        except ValueError as exc:
            self._error(400, str(exc))
            return
        self._error(404, "нет такого адреса")

    def do_POST(self) -> None:
        parsed = urlparse(self.path)
        try:
            if parsed.path == "/api/image":
                self._upload()
                return
            if parsed.path == "/api/test-sheet":
                self._test_sheet(parse_qs(parsed.query))
                return
            if parsed.path == "/api/print":
                self._print()
                return
        except ValueError as exc:
            self._error(400, str(exc))
            return
        except ConnectionError as exc:
            self._error(502, str(exc))
            return
        self._error(404, "нет такого адреса")

    def _meta(self) -> dict:
        return {
            "papers": [paper.to_dict() for paper in PAPERS.values()],
            "defaultPaper": DEFAULT_PAPER,
            "media": [{"id": key, "title": value["title"]} for key, value in MEDIA_TYPES.items()],
            "qualities": [{"id": key, "title": value["title"]} for key, value in QUALITIES.items()],
            "expansions": [
                {"id": "min", "title": "Меньше обрезки"},
                {"id": "driver", "title": "Как у Epson"},
                {"id": "max", "title": "Сильнее за край"},
            ],
        }

    def _upload(self) -> None:
        length = int(self.headers.get("Content-Length", "0") or 0)
        if length <= 0 or length > MAX_UPLOAD:
            raise ValueError("нужен файл изображения до 50 МБ")
        data = self.rfile.read(length)
        try:
            image = open_image(data)
        except Exception as exc:
            raise ValueError("это не изображение JPEG, PNG, WebP, TIFF или BMP") from exc
        token = self.app.set_image(image, "photo", False)
        self._json({"ok": True, "token": token, "width": image.width, "height": image.height})

    def _test_sheet(self, query: dict) -> None:
        settings = _settings(query)
        image = test_sheet(settings["geometry"])
        token = self.app.set_image(image, "пробный лист", True)
        self._json({"ok": True, "token": token, "width": image.width, "height": image.height})

    def _require_image(self, query: dict):
        snapshot = self.app.snapshot()
        if snapshot is None:
            raise ValueError("сначала выберите фотографию")
        image, filename, _test, token = snapshot
        settings = _settings(query)
        oriented, rotated = prepare(image, settings)
        info = describe(oriented, settings, rotated)
        info["filename"] = filename
        info["token"] = token
        return oriented, settings, info

    def _plan(self, query: dict) -> None:
        _image, _settings_ready, info = self._require_image(query)
        self._json(info)

    def _preview(self, query: dict) -> None:
        image, settings, info = self._require_image(query)
        small = scale_geometry(settings["geometry"], 1200)
        raster = render_raster(image, small, settings["expansion"])
        view = sheet_preview(raster, small)
        body = jpeg_bytes(view)
        self.send_response(200)
        self.send_header("Content-Type", "image/jpeg")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Crop-Percent", str(info["cropPercent"]))
        self.end_headers()
        self.wfile.write(body)

    def _print(self) -> None:
        length = int(self.headers.get("Content-Length", "0") or 0)
        if length <= 0 or length > 64 * 1024:
            raise ValueError("пустое задание")
        try:
            body = json.loads(self.rfile.read(length).decode("utf-8"))
        except json.JSONDecodeError as exc:
            raise ValueError("некорректное задание") from exc
        query = {
            "paper": [str(body.get("paper") or DEFAULT_PAPER)],
            "borderless": ["1" if body.get("borderless", True) else "0"],
            "expansion": [str(body.get("expansion") or "driver")],
            "fit": [str(body.get("fit") or "auto")],
        }
        image, settings, info = self._require_image(query)
        media_name = str(body.get("media") or "glossy")
        quality_name = str(body.get("quality") or "high")
        copies = int(body.get("copies") or 1)
        if copies < 1 or copies > 20:
            raise ValueError("число копий от 1 до 20")
        target = transport.parse_target(body.get("target") or {})
        result = run_print(image, settings, target, media_name, quality_name, copies)
        result["cropPercent"] = info["cropPercent"]
        self._json(result)

    def _json(self, payload: dict) -> None:
        raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(raw)

    def _file(self, path: Path, content_type: str) -> None:
        if not path.is_file():
            self._error(404, "нет такого файла")
            return
        data = path.read_bytes()
        self.send_response(200)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def _error(self, code: int, message: str) -> None:
        raw = json.dumps({"ok": False, "error": message}, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)


def make_server(app: Studio, host: str = "127.0.0.1", port: int = 8765) -> ThreadingHTTPServer:
    def factory(request, client_address, server):
        return Handler(request, client_address, server, app)

    last_error = None
    for candidate in range(port, port + 20):
        try:
            return ThreadingHTTPServer((host, candidate), factory)
        except OSError as exc:
            last_error = exc
    raise OSError(f"не удалось занять порт {port}") from last_error
