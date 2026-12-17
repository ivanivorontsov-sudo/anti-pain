#!/bin/sh
# Собирает установщик Windows. Нужны pynsist и makensis (пакет nsis),
# а для tkinter — msiextract (msitools) или wine, чтобы распаковать tcltk.msi
# официального Python 3.12.10 (64-bit) с python.org.
set -eu
cd "$(dirname "$0")/.."
PYVER=3.12.10
find fullsheet -type d -name __pycache__ -print0 | xargs -0 -r rm -rf
cd packaging
if [ ! -f pynsist_pkgs/_tkinter.pyd ] || [ ! -d lib/tk8.6 ]; then
  work=$(mktemp -d)
  curl -fsSL -o "$work/tcltk.msi" "https://www.python.org/ftp/python/$PYVER/amd64/tcltk.msi"
  if command -v msiextract >/dev/null 2>&1; then
    (cd "$work" && msiextract -q tcltk.msi >/dev/null)
    root=$(dirname "$(find "$work" -name _tkinter.pyd | head -n1)")/..
  else
    wine msiexec /a "$(winepath -w "$work/tcltk.msi")" /qn TARGETDIR="$(winepath -w "$work/out")" >/dev/null 2>&1
    root="$work/out"
  fi
  rm -rf pynsist_pkgs lib
  mkdir -p pynsist_pkgs
  cp "$root/DLLs/_tkinter.pyd" "$root/DLLs/tcl86t.dll" "$root/DLLs/tk86t.dll" "$root/DLLs/zlib1.dll" pynsist_pkgs/
  cp "$root/libs/_tkinter.lib" pynsist_pkgs/
  cp -r "$root/Lib/tkinter" pynsist_pkgs/tkinter
  cp -r "$root/tcl" lib
  rm -rf "$work"
fi
cd ..
export PYTHONPATH="$PWD"
python3 -m nsist packaging/installer.cfg
echo "Установщик: packaging/build/VoVesList-Setup-1.1.0.exe"
