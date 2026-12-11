#!/bin/sh
# Run on a Mac signed in to iCloud. Signs only the freshly generated empty template.
set -eu
cd "$(dirname "$0")"
python3 build.py
python3 template_test.py
work=$(mktemp -d)
trap 'rm -f "$work/input.shortcut" "$work/signed.shortcut"; rmdir "$work"' EXIT
plutil -convert binary1 -o "$work/input.shortcut" TalkPlugin-Drive.unsigned.plist
shortcuts sign --mode anyone --input "$work/input.shortcut" --output "$work/signed.shortcut"
python3 -c 'import sys; from pathlib import Path; assert Path(sys.argv[1]).read_bytes()[:4] == b"AEA1"' "$work/signed.shortcut"
cp "$work/signed.shortcut" TalkPlugin-Drive.shortcut
