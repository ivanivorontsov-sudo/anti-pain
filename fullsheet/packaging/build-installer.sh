#!/bin/sh
# Собирает установщик Windows. Нужны pynsist и makensis (пакет nsis).
set -eu
cd "$(dirname "$0")/.."
find fullsheet -type d -name __pycache__ -print0 | xargs -0 -r rm -rf
export PYTHONPATH="$PWD"
python3 -m nsist packaging/installer.cfg
echo "Установщик: packaging/build/VoVesList-Setup-1.0.1.exe"
