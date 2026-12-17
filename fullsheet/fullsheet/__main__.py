# SPDX-License-Identifier: AGPL-3.0-or-later
"""Запуск окна печати и печать из командной строки."""

from __future__ import annotations

import argparse
import sys
import webbrowser

from . import transport
from .discover import list_printers
from .imageutil import open_image
from .papers import DEFAULT_PAPER


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        prog="fullsheet",
        description="Печать фото на весь лист Epson L3260: Wi‑Fi и USB в Windows.",
    )
    parser.add_argument("--host", default="127.0.0.1", help="адрес окна программы")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--no-browser", action="store_true", help="для serve: не открывать браузер")
    parser.add_argument("--web", action="store_true", help="старое окно в браузере вместо обычного окна")
    sub = parser.add_subparsers(dest="command")

    printers = sub.add_parser("printers", help="найти принтеры в сети и в Windows")
    printers.add_argument("--no-scan", action="store_true", help="только очереди Windows, без поиска в сети")

    gui_cmd = sub.add_parser("gui", help="обычное окно Windows без браузера (по умолчанию)")
    gui_cmd.add_argument("image", nargs="?", help="сразу открыть это фото")
    sub.add_parser("serve", help="окно печати в браузере (запасной вариант)")

    print_cmd = sub.add_parser("print", help="напечатать файл")
    print_cmd.add_argument("image")
    print_cmd.add_argument("--address", required=True, help="IP принтера или имя очереди Windows")
    print_cmd.add_argument("--windows", action="store_true", help="--address это очередь Windows")
    print_cmd.add_argument("--port", type=int, default=9100)
    print_cmd.add_argument("--paper", default=DEFAULT_PAPER)
    print_cmd.add_argument("--borderless", action=argparse.BooleanOptionalAction, default=True)
    print_cmd.add_argument("--expansion", choices=("min", "driver", "max"), default="driver")
    print_cmd.add_argument("--fit", choices=("auto", "file"), default="auto")
    print_cmd.add_argument("--media", default="glossy")
    print_cmd.add_argument("--quality", default="high")
    print_cmd.add_argument("--copies", type=int, default=1)

    argv = list(sys.argv[1:] if argv is None else argv)
    if len(argv) == 1 and not argv[0].startswith("-") and argv[0] not in ("printers", "gui", "serve", "print"):
        argv = ["gui", argv[0]]  # фото, брошенное на значок программы
    args = parser.parse_args(argv)
    if args.command == "printers":
        return _printers(scan=not args.no_scan)
    if args.command == "print":
        return _print(args)
    if args.command == "serve" or args.web:
        return _serve(args.host, args.port, open_browser=not args.no_browser)
    return _gui(getattr(args, "image", None))


def _gui(image: str | None) -> int:
    from . import gui

    if not gui.available():
        print("В этой сборке Python нет tkinter — открываю запасное окно в браузере.", file=sys.stderr)
        return _serve("127.0.0.1", 8765, open_browser=True)
    return gui.main([image] if image else [])


def _serve(host: str, port: int, open_browser: bool) -> int:
    if host not in ("127.0.0.1", "localhost", "::1"):
        print("Окно открывается только на этом компьютере.", file=sys.stderr)
        return 2
    from .server import Studio, make_server

    server = make_server(Studio(), host, port)
    bound_host, bound_port = server.server_address[:2]
    url = f"http://{bound_host}:{bound_port}/"
    print(f"Во весь лист: {url}")
    print("Закройте это окно, чтобы остановить программу.")
    if open_browser:
        webbrowser.open(url)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print()
    finally:
        server.server_close()
    return 0


def _printers(scan: bool) -> int:
    found = list_printers(scan=scan, force=True)
    if not found:
        print("Принтеры не видны. Впишите IP L3260 в окне программы.")
        return 0
    for item in found:
        mark = "L3260" if item.get("preferred") else "     "
        if item["kind"] == "tcp":
            where = f"{item['host']}:{item['port']}"
        else:
            where = item.get("name", "")
        print(f"{mark}  {item['label']}  ·  {item['detail']}  ·  {where}")
    return 0


def _print(args) -> int:
    """Та же печать, что в окне: очередь Windows — через драйвер, адрес — ESC/P-R."""
    from .jobs import make_settings, prepare, run_print

    copies = args.copies
    if copies < 1 or copies > 20:
        print("Число копий от 1 до 20.", file=sys.stderr)
        return 2
    settings = make_settings(args.paper, bool(args.borderless), args.expansion, args.fit)
    with open(args.image, "rb") as handle:
        image = open_image(handle.read())
    image, _rotated = prepare(image, settings)
    if args.windows:
        target = transport.parse_target({"kind": "windows", "name": args.address})
    else:
        host, port = _split_address(args.address, args.port)
        target = transport.parse_target({"kind": "tcp", "host": host, "port": port})
    result = run_print(image, settings, target, args.media, args.quality, copies)
    how = "драйвер Windows" if result["via"] == "driver" else f"ESC/P-R, {result['bytes']} байт"
    print(f"Отправлено на {target.label()} ({how}), копий: {copies}.")
    print(result["note"])
    return 0


def _split_address(address: str, default_port: int) -> tuple[str, int]:
    if address.count(":") == 1 and not address.startswith("["):
        host, port_text = address.rsplit(":", 1)
        if port_text.isdigit():
            return host, int(port_text)
    return address, default_port


if __name__ == "__main__":
    raise SystemExit(main())
