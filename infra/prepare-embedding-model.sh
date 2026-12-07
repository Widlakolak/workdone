#!/bin/sh
set -eu
[ "$#" -eq 1 ] || { printf 'Użycie: %s KATALOG_MODELU\n' "$0" >&2; exit 2; }
root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
exec python3 "$root/embedding-worker/artifacts.py" prepare "$1"
