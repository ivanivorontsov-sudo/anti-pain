# SPDX-License-Identifier: AGPL-3.0-or-later
"""Запуск окна печати и печать из командной строки."""

from __future__ import annotations

import argparse
import sys
import webbrowser

from . import transport
from .discover import list_printers
from .escpr import encode_job
from .imageutil import open_image, orient, raster_bytes, render_raster
from .papers import DEFAULT_PAPER, get_paper, media_id, quality_byte
from .server import Studio, make_server


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        prog="fullsheet",
        description="Печать фото на весь лист Epson L3260: Wi‑Fi и USB в Windows.",
    )
    parser.add_argument("--host", default="127.0.0.1", help="адрес окна программы")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--no-browser", action="store_true")
    sub = parser.add_subparsers(dest="command")

    printers = sub.add_parser("printers", help="найти принтеры в сети и в Windows")
    printers.add_argument("--no-scan", action="store_true", help="только очереди Windows, без поиска в сети")

    sub.add_parser("serve", help="открыть окно печати")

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

    args = parser.parse_args(argv)
    if args.command == "printers":
        return _printers(scan=not args.no_scan)
    if args.command == "print":
        return _print(args)
    return _serve(args.host, args.port, open_browser=not args.no_browser)


def _serve(host: str, port: int, open_browser: bool) -> int:
    if host not in ("127.0.0.1", "localhost", "::1"):
        print("Окно открывается только на этом компьютере.", file=sys.stderr)
        return 2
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
    paper = get_paper(args.paper)
    geometry = paper.geometry(bool(args.borderless))
    with open(args.image, "rb") as handle:
        image = open_image(handle.read())
    image, _rotated = orient(image, geometry, args.expansion, args.fit)
    raster = render_raster(image, geometry, args.expansion)
    payload = encode_job(raster_bytes(raster), geometry, media_id(args.media), quality_byte(args.quality))
    if args.windows:
        target = transport.parse_target({"kind": "windows", "name": args.address})
    else:
        host, port = _split_address(args.address, args.port)
        target = transport.parse_target({"kind": "tcp", "host": host, "port": port})
    copies = args.copies
    if copies < 1 or copies > 20:
        print("Число копий от 1 до 20.", file=sys.stderr)
        return 2
    for _copy in range(copies):
        transport.transmit(target, payload)
    print(f"Отправлено {len(payload)} байт на {target.label()}, копий: {copies}.")
    return 0


def _split_address(address: str, default_port: int) -> tuple[str, int]:
    if address.count(":") == 1 and not address.startswith("["):
        host, port_text = address.rsplit(":", 1)
        if port_text.isdigit():
            return host, int(port_text)
    return address, default_port


if __name__ == "__main__":
    raise SystemExit(main())
