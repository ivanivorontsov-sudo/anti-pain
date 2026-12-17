# SPDX-License-Identifier: AGPL-3.0-or-later
"""Печать через драйвер без полей, PrintTicket и окно без браузера — без принтера."""

from __future__ import annotations

import os
import struct
import tempfile
import unittest
import xml.dom.minidom
from unittest import mock

from PIL import Image

from fullsheet import __main__ as cli
from fullsheet import jobs, printticket, transport, winprint
from fullsheet.gui import printer_choice, png_base64
from fullsheet.pagefit import DeviceCaps, describe_margins, place, target_rect


def caps(phys_w, phys_h, off_x, off_y, horz, vert, dpi=360):
    return DeviceCaps(phys_w, phys_h, off_x, off_y, horz, vert, dpi, dpi)


# 10×15 при 360 dpi с полями 3 мм (42 точки) — типичный формат драйвера «с полями».
WITH_MARGINS = caps(1440, 2160, 42, 42, 1440 - 84, 2160 - 84)
# Драйвер без полей: область печати шире листа на вылет (как у Epson borderless).
BORDERLESS_BLEED = caps(1440, 2160, 0, 0, 1512, 2272)
# Драйвер без полей, область печати ровно равна листу.
BORDERLESS_EXACT = caps(1440, 2160, 0, 0, 1440, 2160)


class PageFitTest(unittest.TestCase):
    def test_paper_rect_starts_before_printable_origin(self):
        # Старый код рисовал в (0,0, HORZRES, VERTRES) — внутри полей. Теперь от края листа.
        self.assertEqual(target_rect(WITH_MARGINS), (-42, -42, 1440, 2160))

    def test_margins_measured_from_device_caps(self):
        self.assertEqual(WITH_MARGINS.margins_px(), (42, 42, 42, 42))
        left, top, right, bottom = WITH_MARGINS.margins_mm()
        self.assertAlmostEqual(left, 2.963, places=2)
        self.assertFalse(WITH_MARGINS.is_borderless())
        self.assertIn("слева 3,0", describe_margins(WITH_MARGINS))

    def test_borderless_detected(self):
        self.assertTrue(BORDERLESS_EXACT.is_borderless())
        self.assertTrue(BORDERLESS_BLEED.is_borderless())
        self.assertEqual(BORDERLESS_BLEED.margins_px(), (0, 0, 0, 0))

    def test_asymmetric_bottom_margin(self):
        tall_bottom = caps(2976, 4209, 42, 42, 2976 - 84, 4209 - 42 - 170)
        self.assertEqual(tall_bottom.margins_px(), (42, 42, 42, 170))

    def test_bleed_area_is_covered(self):
        p = place(BORDERLESS_BLEED, 1440, 2160)
        self.assertEqual((p.dest_x, p.dest_y, p.dest_w, p.dest_h), (0, 0, 1512, 2272))

    def test_cover_keeps_aspect(self):
        for c in (WITH_MARGINS, BORDERLESS_BLEED, BORDERLESS_EXACT):
            for size in ((4000, 3000), (3000, 4000), (1440, 2160), (100, 1000)):
                p = place(c, *size)
                self.assertLessEqual(p.src_w, size[0])
                self.assertLessEqual(p.src_h, size[1])
                src_ratio = p.src_w / p.src_h
                dst_ratio = p.dest_w / p.dest_h
                self.assertAlmostEqual(src_ratio, dst_ratio, delta=dst_ratio * 0.01)
                # Кадр по центру
                self.assertLessEqual(abs((size[0] - p.src_w) - 2 * p.src_x), 1)
                self.assertLessEqual(abs((size[1] - p.src_h) - 2 * p.src_y), 1)

    def test_paper_shaped_image_not_cropped_on_margin_form(self):
        p = place(WITH_MARGINS, 1440, 2160)
        self.assertEqual((p.src_x, p.src_y, p.src_w, p.src_h), (0, 0, 1440, 2160))

    def test_from_getter(self):
        values = {8: 100, 10: 200, 88: 300, 90: 300, 110: 110, 111: 210, 112: 5, 113: 5}
        c = DeviceCaps.from_getter(lambda index: values.get(index, 0))
        self.assertEqual(c.margins_px(), (5, 5, 5, 5))

    def test_empty_image_rejected(self):
        with self.assertRaises(ValueError):
            place(WITH_MARGINS, 0, 10)


class BitmapTest(unittest.TestCase):
    def test_bottom_up_bgr_with_padding(self):
        image = Image.new("RGB", (3, 2))
        image.putpixel((0, 0), (255, 0, 0))  # верх-лево: красный
        image.putpixel((2, 1), (0, 0, 255))  # низ-право: синий
        header, pixels, width, height = winprint._bitmap(image)
        size, w, h, planes, bpp, compression, image_size = struct.unpack("<IiiHHII", header[:24])
        self.assertEqual((size, w, h, planes, bpp, compression), (40, 3, 2, 1, 24, 0))
        stride = 12  # 9 байт строки + 3 байта выравнивания
        self.assertEqual(image_size, stride * 2)
        self.assertEqual(len(pixels), stride * 2)
        # Первая строка DIB — нижняя строка картинки; BGR.
        self.assertEqual(pixels[6:9], bytes((255, 0, 0)))
        self.assertEqual(pixels[stride : stride + 3], bytes((0, 0, 255)))

    def test_crop_for_page(self):
        image = Image.new("RGB", (400, 300))
        p = place(BORDERLESS_EXACT, 400, 300)
        cropped = winprint.crop_for_page(image, p)
        self.assertEqual(cropped.size, (p.src_w, p.src_h))
        self.assertAlmostEqual(cropped.width / cropped.height, 1440 / 2160, delta=0.01)


class PrintTicketTest(unittest.TestCase):
    def test_delta_ticket_is_valid_print_schema_xml(self):
        data = printticket.borderless_delta(True)
        doc = xml.dom.minidom.parseString(data)
        root = doc.documentElement
        self.assertEqual(root.namespaceURI, printticket.PSF)
        self.assertEqual(root.localName, "PrintTicket")
        self.assertIn('name="psk:PageBorderless"', data.decode())
        self.assertTrue(printticket.ticket_borderless(data))
        self.assertFalse(printticket.ticket_borderless(printticket.borderless_delta(False)))

    def test_ticket_without_feature(self):
        ticket = (
            f'<psf:PrintTicket xmlns:psf="{printticket.PSF}" xmlns:psk="{printticket.PSK}" version="1">'
            '<psf:Feature name="psk:PageMediaSize"><psf:Option name="psk:ISOA4"/></psf:Feature>'
            "</psf:PrintTicket>"
        )
        self.assertIsNone(printticket.ticket_borderless(ticket))

    def test_driver_resolved_conflict(self):
        ticket = (
            '<psf:PrintTicket xmlns:psf="x" xmlns:psk="y">'
            '<psf:Feature name="psk:PageBorderless"><psf:Option name="psk:None"/></psf:Feature>'
            "</psf:PrintTicket>"
        )
        self.assertFalse(printticket.ticket_borderless(ticket))

    def test_not_windows(self):
        if os.name == "nt":
            self.skipTest("только вне Windows")
        result, why = printticket.request_borderless("EPSON L3260", b"\0" * 220)
        self.assertIsNone(result)
        self.assertIn("Windows", why)


class NoteTest(unittest.TestCase):
    def test_borderless_confirmed(self):
        note = winprint.compose_note("10 x 15 см (Без полей)", True, True, BORDERLESS_BLEED, "", False)
        self.assertIn("подтвердил печать без полей", note)

    def test_driver_kept_margins_is_reported_honestly(self):
        note = winprint.compose_note("A4", True, True, WITH_MARGINS, "драйвер не поддерживает", True)
        self.assertIn("непечатаемые поля", note)
        self.assertIn("Настройки драйвера", note)
        self.assertIn("Wi‑Fi", note)
        self.assertIn("ваши «Настройки драйвера»", note)


class SavedDevmodeTest(unittest.TestCase):
    def test_roundtrip_per_printer(self):
        with tempfile.TemporaryDirectory() as tmp, mock.patch.dict(os.environ, {"APPDATA": tmp}):
            self.assertIsNone(winprint.load_saved_devmode("EPSON L3260 Series"))
            winprint.save_devmode("EPSON L3260 Series", b"devmode-bytes")
            self.assertEqual(winprint.load_saved_devmode("EPSON L3260 Series"), b"devmode-bytes")
            self.assertIsNone(winprint.load_saved_devmode("Other"))
            winprint.forget_devmode("EPSON L3260 Series")
            self.assertIsNone(winprint.load_saved_devmode("EPSON L3260 Series"))


class RunPrintTest(unittest.TestCase):
    def setUp(self):
        self.image = Image.new("RGB", (3000, 2000), (200, 30, 30))

    def test_windows_queue_goes_through_driver_not_raw(self):
        settings = jobs.make_settings("photo-10x15", True, "driver", "auto")
        oriented, _ = jobs.prepare(self.image, settings)
        target = transport.parse_target({"kind": "windows", "name": "EPSON L3260 Series"})
        with mock.patch.object(winprint, "print_via_driver", return_value="ok") as driver, mock.patch.object(
            winprint, "write_raw"
        ) as raw:
            result = jobs.run_print(oriented, settings, target, copies=2)
        raw.assert_not_called()
        bitmap = driver.call_args.args[1]
        # Драйверу уходит ровно лист (без вылета ESC/P-R) — вылет добавит сам драйвер.
        self.assertEqual(bitmap.size, (1440, 2160))
        self.assertEqual(driver.call_args.args[2:], ("photo-10x15", True, 2))
        self.assertEqual(result["via"], "driver")

    def test_wifi_goes_escpr(self):
        settings = jobs.make_settings("photo-10x15", True, "driver", "auto")
        oriented, _ = jobs.prepare(self.image, settings)
        target = transport.parse_target({"kind": "tcp", "host": "192.168.1.20", "port": 9100})
        with mock.patch.object(transport, "transmit") as send:
            result = jobs.run_print(oriented, settings, target)
        self.assertEqual(send.call_count, 1)
        payload = send.call_args.args[1]
        self.assertIn(b"ESCPRLib", payload[:200])
        self.assertIn(b"setj", payload)
        self.assertIn(b"dsnd", payload)
        self.assertEqual(result["via"], "escpr")

    def test_copies_validated(self):
        settings = jobs.make_settings()
        target = transport.parse_target({"kind": "tcp", "host": "10.0.0.2"})
        with self.assertRaises(ValueError):
            jobs.run_print(self.image, settings, target, copies=21)

    def test_bad_settings(self):
        with self.assertRaises(ValueError):
            jobs.make_settings("photo-10x15", True, "huge", "auto")


class CliTest(unittest.TestCase):
    def test_cli_windows_uses_driver(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "a.png")
            Image.new("RGB", (600, 400), "green").save(path)
            with mock.patch.object(winprint, "print_via_driver", return_value="ok") as driver, mock.patch.object(
                winprint, "write_raw"
            ) as raw:
                code = cli.main(["print", path, "--windows", "--address", "EPSON L3260 Series", "--paper", "a4"])
        self.assertEqual(code, 0)
        raw.assert_not_called()
        driver.assert_called_once()

    def test_default_launch_is_window_not_browser(self):
        with mock.patch.object(cli, "_gui", return_value=0) as gui, mock.patch.object(
            cli, "_serve", return_value=0
        ) as serve:
            self.assertEqual(cli.main([]), 0)
        gui.assert_called_once_with(None)
        serve.assert_not_called()

    def test_photo_dropped_on_icon_opens_window(self):
        with mock.patch.object(cli, "_gui", return_value=0) as gui:
            cli.main(["C:/Фото/снимок.jpg"])
        gui.assert_called_once_with("C:/Фото/снимок.jpg")

    def test_browser_only_on_request(self):
        with mock.patch.object(cli, "_serve", return_value=0) as serve:
            cli.main(["--no-browser", "serve"])
        serve.assert_called_once()


class GuiLogicTest(unittest.TestCase):
    PRINTERS = [
        {"kind": "windows", "name": "EPSON L3260 Series", "label": "EPSON L3260 Series"},
        {"kind": "tcp", "host": "192.168.1.20", "port": 9100, "label": "EPSON L3260 (Wi‑Fi)"},
    ]

    def test_ip_overrides_list(self):
        target = printer_choice(self.PRINTERS, "EPSON L3260 Series", " 192.168.1.33 ")
        self.assertEqual((target.kind, target.host, target.port), ("tcp", "192.168.1.33", 9100))
        target = printer_choice(self.PRINTERS, "", "192.168.1.33:631")
        self.assertEqual(target.port, 631)

    def test_list_choice(self):
        target = printer_choice(self.PRINTERS, "EPSON L3260 Series", "")
        self.assertEqual((target.kind, target.name), ("windows", "EPSON L3260 Series"))
        target = printer_choice(self.PRINTERS, "EPSON L3260 (Wi‑Fi)", "")
        self.assertEqual(target.host, "192.168.1.20")

    def test_nothing_chosen(self):
        with self.assertRaises(ValueError):
            printer_choice(self.PRINTERS, "", "")

    def test_preview_png_roundtrip(self):
        import base64
        from io import BytesIO

        settings = jobs.make_settings("a4", False, "driver", "auto")
        image, _ = jobs.prepare(Image.new("RGB", (800, 600), "blue"), settings)
        view = jobs.preview(image, settings, 300)
        decoded = Image.open(BytesIO(base64.b64decode(png_base64(view))))
        self.assertEqual(decoded.size, view.size)
        self.assertLessEqual(max(view.size), 300)
        # Лист с полями: по краю белая кромка, в середине — снимок.
        self.assertEqual(view.getpixel((0, 0)), (255, 255, 255))
        self.assertEqual(view.getpixel((view.width // 2, view.height // 2)), (0, 0, 255))


if __name__ == "__main__":
    unittest.main()
