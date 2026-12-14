# SPDX-License-Identifier: AGPL-3.0-or-later
"""Проверки геометрии листа, ESC/P-R и окна печати без принтера."""

from __future__ import annotations

import json
import socket
import threading
import unittest
import urllib.error
import urllib.request
from datetime import datetime
from io import BytesIO

from PIL import Image

from fullsheet import transport, winprint
from fullsheet.escpr import encode_job, encode_row, job_header, rle_rgb
from fullsheet.forms import choose_form
from fullsheet.imageutil import crop_outside, open_image, orient, page_image, render_raster
from fullsheet.papers import Geometry, Paper, get_paper
from fullsheet.server import Studio, make_server
from fullsheet.winprint import list_printers


def _decode_rle(data: bytes, pixels: int) -> bytes:
    out = bytearray()
    index = 0
    produced = 0
    while produced < pixels:
        marker = data[index]
        index += 1
        if marker >= 128:
            repeat = 257 - marker
            pixel = data[index : index + 3]
            index += 3
            out += pixel * repeat
            produced += repeat
        else:
            repeat = marker + 1
            size = repeat * 3
            out += data[index : index + size]
            index += size
            produced += repeat
    if produced != pixels:
        raise AssertionError(f"decoded {produced}, expected {pixels}")
    return bytes(out)


def _setj(blob: bytes):
    marker = b"\x1bj" + (22).to_bytes(4, "little") + b"setj"
    index = blob.index(marker) + len(marker)
    params = blob[index : index + 22]
    return {
        "width": int.from_bytes(params[0:4], "big"),
        "height": int.from_bytes(params[4:8], "big"),
        "top": int.from_bytes(params[8:10], "big", signed=True),
        "left": int.from_bytes(params[10:12], "big", signed=True),
        "printable_w": int.from_bytes(params[12:16], "big"),
        "printable_h": int.from_bytes(params[16:20], "big"),
        "dpi": params[20],
    }


class RleTests(unittest.TestCase):
    def test_roundtrip_and_fallback(self):
        samples = [
            b"\xff\x00\x00",
            b"\x10\x20\x30" * 2,
            b"\x01\x02\x03" * 140,
            bytes((index * 17) & 255 for index in range(90)),
        ]
        for row in samples:
            if len(row) % 3:
                row = row[: len(row) - len(row) % 3]
            packed, compressed = rle_rgb(row)
            if compressed:
                self.assertLessEqual(len(packed), len(row))
                self.assertEqual(_decode_rle(packed, len(row) // 3), row)
            else:
                self.assertEqual(packed, row)
            packet = encode_row(row, 7)
            self.assertIn(b"dsnd", packet)
            self.assertEqual(packet[0:2], b"\x1bd")

    def test_repeat_marker(self):
        packed, compressed = rle_rgb(b"\xaa\xbb\xcc" * 3)
        self.assertTrue(compressed)
        self.assertEqual(packed[0], 0xFE)
        self.assertEqual(packed[1:4], b"\xaa\xbb\xcc")


class JobTests(unittest.TestCase):
    when = datetime(2026, 12, 14, 12, 0, 0)

    def test_borderless_photo_uses_negative_margins(self):
        geom = get_paper("photo-10x15").geometry(True)
        header = job_header(geom, 0x0B, 2, self.when)
        self.assertIn(b"ESCPR", header)
        self.assertIn(b"REMOTE1", header)
        self.assertIn(b"EJL 1284.4", header)
        fields = _setj(header)
        self.assertEqual(fields["width"], 1440)
        self.assertEqual(fields["height"], 2160)
        self.assertEqual(fields["top"], -42)
        self.assertEqual(fields["left"], -36)
        self.assertEqual(fields["printable_w"], 1512)
        self.assertEqual(fields["printable_h"], 2272)
        self.assertEqual(fields["dpi"], 0)
        setq = header.index(b"setq")
        self.assertEqual(header[setq + 4], 0x0B)
        self.assertEqual(header[setq + 5], 2)

    def test_a4_border_and_experimental_bleed(self):
        bordered = _setj(job_header(get_paper("a4").geometry(False), 0, 1, self.when))
        self.assertEqual((bordered["top"], bordered["left"]), (42, 42))
        self.assertEqual((bordered["printable_w"], bordered["printable_h"]), (2892, 4125))
        bleed = _setj(job_header(get_paper("a4").geometry(True), 0x0B, 2, self.when))
        self.assertEqual((bleed["top"], bleed["left"]), (-42, -36))
        self.assertEqual((bleed["printable_w"], bleed["printable_h"]), (3048, 4321))

    def test_line_count_matches_raster(self):
        paper = Paper("tiny", "tiny", "", 1, 8, 6, True, 10, 12)
        geom = Geometry(paper, True, -1, -1, -1, -2, 10, 9)
        raster = b"\x11\x22\x33" * (geom.printable_w * geom.printable_h)
        job = encode_job(raster, geom, 0x0B, 2, self.when)
        self.assertEqual(job.count(b"dsnd"), geom.printable_h)
        self.assertIn(b"endp", job)
        self.assertIn(b"endj", job)
        self.assertTrue(job.endswith(b"\x1b\x00\x00\x00"))


class ImageTests(unittest.TestCase):
    def test_auto_rotation_keeps_more_of_a_landscape_photo(self):
        geom = get_paper("photo-10x15").geometry(True)
        wide = Image.new("RGB", (2160, 1440), (200, 10, 10))
        turned, rotated = orient(wide, geom, "min", "auto")
        self.assertTrue(rotated)
        self.assertEqual(turned.size, (1440, 2160))
        kept, rotated_file = orient(wide, geom, "min", "file")
        self.assertFalse(rotated_file)
        self.assertIs(kept, wide)

    def test_driver_bleed_crops_more_than_minimum(self):
        geom = get_paper("photo-10x15").geometry(True)
        exact = Image.new("RGB", (1440, 2160), (255, 0, 0))
        self.assertAlmostEqual(crop_outside(exact, geom, "min"), 0, places=2)
        expected = 1 - (1440 * 2160) / (1512 * 2272)
        self.assertAlmostEqual(crop_outside(exact, geom, "driver"), expected, places=2)
        raster = render_raster(exact, geom, "driver")
        self.assertEqual(raster.size, (1512, 2272))
        self.assertEqual(raster.getpixel((36, 42)), (255, 0, 0))
        self.assertEqual(raster.getpixel((0, 0)), (255, 0, 0))
        sheet = page_image(raster, geom)
        self.assertEqual(sheet.size, (1440, 2160))


class FormTests(unittest.TestCase):
    names = [
        "A4",
        "10 x 15 см (4 x 6 in)",
        "10 x 15 см (4 x 6 in) (Без полей)",
        "9 x 13 см (3,5 x 5 in) (Без полей)",
        "Соотношение сторон 16:9 (Без полей)",
        "100 x 148 мм (Без полей)",
        "Letter",
    ]

    def test_picks_the_borderless_epson_form(self):
        index = choose_form(self.names, "photo-10x15", True)
        self.assertEqual(self.names[index], "10 x 15 см (4 x 6 in) (Без полей)")

    def test_picks_the_bordered_form_when_margins_are_requested(self):
        index = choose_form(self.names, "photo-10x15", False)
        self.assertEqual(self.names[index], "10 x 15 см (4 x 6 in)")

    def test_a4_does_not_match_the_photo_size(self):
        self.assertEqual(self.names[choose_form(self.names, "a4", False)], "A4")
        self.assertIsNone(choose_form(["10 x 15 см (4 x 6 in) (Без полей)"], "a4", True))

    def test_exif_orientation_and_alpha(self):
        image = Image.new("RGB", (4, 2), (0, 255, 0))
        exif = Image.Exif()
        exif[274] = 6  # поворот 90° по часовой
        buffer = BytesIO()
        image.save(buffer, format="JPEG", exif=exif)
        opened = open_image(buffer.getvalue())
        self.assertEqual(opened.size, (2, 4))

        rgba = Image.new("RGBA", (2, 2), (0, 0, 255, 0))
        raw = BytesIO()
        rgba.save(raw, format="PNG")
        flat = open_image(raw.getvalue())
        self.assertEqual(flat.getpixel((0, 0)), (255, 255, 255))


class WindowTests(unittest.TestCase):
    def setUp(self):
        self.app = Studio()
        self.httpd = make_server(self.app, "127.0.0.1", 0)
        self.port = self.httpd.server_address[1]
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()
        self.original = transport.transmit
        self.sent = []

        def capture(target, payload):
            self.sent.append((target, payload))

        transport.transmit = capture

    def tearDown(self):
        transport.transmit = self.original
        self.httpd.shutdown()
        self.httpd.server_close()
        self.thread.join(timeout=3)

    def _url(self, path: str) -> str:
        return f"http://127.0.0.1:{self.port}{path}"

    def _open(self, path: str, data: bytes | None = None, content_type: str | None = None):
        headers = {}
        if content_type:
            headers["Content-Type"] = content_type
        request = urllib.request.Request(self._url(path), data=data, headers=headers, method="POST" if data is not None else "GET")
        try:
            with urllib.request.urlopen(request) as response:
                return response.status, response.read(), response.headers
        except urllib.error.HTTPError as exc:
            return exc.code, exc.read(), exc.headers

    def test_page_and_meta(self):
        status, body, _headers = self._open("/")
        self.assertEqual(status, 200)
        self.assertIn("Во весь лист".encode(), body)
        status, body, _headers = self._open("/api/meta")
        meta = json.loads(body)
        photo = next(item for item in meta["papers"] if item["id"] == "photo-10x15")
        self.assertTrue(photo["officialBorderless"])
        a4 = next(item for item in meta["papers"] if item["id"] == "a4")
        self.assertFalse(a4["officialBorderless"])
        status, body, _headers = self._open("/api/printers?scan=0")
        self.assertEqual(json.loads(body)["printers"], list_printers())

    def test_preview_is_full_bleed_and_print_job_matches(self):
        image = Image.new("RGB", (80, 120), (240, 16, 16))
        raw = BytesIO()
        image.save(raw, format="PNG")
        status, _body, _headers = self._open("/api/image", raw.getvalue(), "image/png")
        self.assertEqual(status, 200)

        status, jpeg, _headers = self._open("/api/preview.jpg?paper=photo-10x15&borderless=1&expansion=driver&fit=auto")
        self.assertEqual(status, 200)
        self.assertTrue(jpeg.startswith(b"\xff\xd8"))
        with Image.open(BytesIO(jpeg)) as preview:
            self.assertEqual(preview.getpixel((0, 0)), (240, 16, 16))
            self.assertGreater(preview.height, preview.width)

        status, body, _headers = self._open("/api/plan?paper=a4&borderless=1&expansion=driver&fit=file")
        plan = json.loads(body)
        self.assertTrue(plan["warning"])
        self.assertIn("100×148", plan["note"])

        status, body, _headers = self._open(
            "/api/print",
            json.dumps(
                {
                    "target": {"kind": "tcp", "host": "127.0.0.1", "port": 9100},
                    "paper": "photo-10x15",
                    "borderless": True,
                    "expansion": "driver",
                    "fit": "auto",
                    "media": "glossy",
                    "quality": "high",
                    "copies": 1,
                }
            ).encode(),
            "application/json",
        )
        self.assertEqual(status, 200, body)
        self.assertEqual(len(self.sent), 1)
        target, payload = self.sent[0]
        self.assertEqual(target.host, "127.0.0.1")
        fields = _setj(payload)
        self.assertEqual((fields["printable_w"], fields["printable_h"]), (1512, 2272))
        self.assertEqual(payload.count(b"dsnd"), 2272)
        self.assertEqual(fields["top"], -42)

    def test_bordered_preview_keeps_a_white_margin(self):
        image = Image.new("RGB", (40, 60), (0, 0, 200))
        raw = BytesIO()
        image.save(raw, format="PNG")
        self._open("/api/image", raw.getvalue(), "image/png")
        status, jpeg, _headers = self._open("/api/preview.jpg?paper=a4&borderless=0&expansion=driver&fit=auto")
        self.assertEqual(status, 200)
        with Image.open(BytesIO(jpeg)) as preview:
            corner = preview.getpixel((0, 0))
            center = preview.getpixel((preview.width // 2, preview.height // 2))
            self.assertGreater(min(corner), 245)
            self.assertGreater(center[2], 150)
            self.assertLess(center[0], 40)

    def test_refuses_a_bad_address_before_sending(self):
        image = Image.new("RGB", (8, 8), "white")
        raw = BytesIO()
        image.save(raw, format="PNG")
        self._open("/api/image", raw.getvalue(), "image/png")
        status, body, _headers = self._open(
            "/api/print",
            json.dumps({"target": {"kind": "tcp", "host": "bad host"}, "paper": "photo-10x15"}).encode(),
            "application/json",
        )
        self.assertEqual(status, 400)
        self.assertIn("адрес", json.loads(body)["error"])
        self.assertEqual(self.sent, [])

    def test_windows_queue_uses_the_epson_driver(self):
        image = Image.new("RGB", (20, 30), (9, 9, 9))
        raw = BytesIO()
        image.save(raw, format="PNG")
        self._open("/api/image", raw.getvalue(), "image/png")
        seen = {}

        def fake(name, bitmap, paper_id, borderless, copies):
            seen["name"] = name
            seen["size"] = bitmap.size
            seen["paper"] = paper_id
            seen["borderless"] = borderless
            seen["copies"] = copies
            return "драйвер"

        original = winprint.print_via_driver
        winprint.print_via_driver = fake
        try:
            status, body, _headers = self._open(
                "/api/print",
                json.dumps(
                    {
                        "target": {"kind": "windows", "name": "EPSON L3260 Series"},
                        "paper": "photo-10x15",
                        "borderless": True,
                        "copies": 2,
                    }
                ).encode(),
                "application/json",
            )
        finally:
            winprint.print_via_driver = original
        self.assertEqual(status, 200, body)
        self.assertEqual(seen["name"], "EPSON L3260 Series")
        self.assertEqual(seen["size"], (1440, 2160))
        self.assertEqual(seen["paper"], "photo-10x15")
        self.assertTrue(seen["borderless"])
        self.assertEqual(seen["copies"], 2)
        self.assertEqual(json.loads(body)["via"], "driver")
        self.assertEqual(self.sent, [])


class SocketTests(unittest.TestCase):
    def test_tcp_delivers_the_job(self):
        received = bytearray()
        ready = threading.Event()

        def serve():
            listener = socket.socket()
            listener.bind(("127.0.0.1", 0))
            listener.listen(1)
            ready.port = listener.getsockname()[1]
            ready.set()
            conn, _addr = listener.accept()
            conn.settimeout(3)
            while True:
                try:
                    chunk = conn.recv(65536)
                except socket.timeout:
                    break
                if not chunk:
                    break
                received.extend(chunk)
            conn.close()
            listener.close()

        thread = threading.Thread(target=serve, daemon=True)
        thread.start()
        self.assertTrue(ready.wait(2))
        payload = b"\x1b@fullsheet-test"
        transport.send_tcp("127.0.0.1", ready.port, payload, timeout=5)
        thread.join(timeout=3)
        self.assertEqual(bytes(received), payload)


if __name__ == "__main__":
    unittest.main()
