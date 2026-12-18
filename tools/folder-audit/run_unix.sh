#!/bin/sh
set -eu
cd "$(dirname "$0")"
exec python3 folder_audit_gui.py
