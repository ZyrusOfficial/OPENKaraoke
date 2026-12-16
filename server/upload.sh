#!/usr/bin/env bash
# Upload one karaoke file to the catalog server — no login, just the key.
#
#   KARAOKE_UPLOAD_KEY=... bash upload.sh song.mp3 "My Song" "Artist" "OPM"
#
# The key is read from the environment (or ~/.config/openkaraoke/upload_key),
# never from an interactive prompt, so it can run unattended — from a script,
# from CI, or from the agent.
set -euo pipefail

BASE_URL="${KARAOKE_BASE_URL:-https://openkaraoke-catalog.<your-subdomain>.workers.dev}"
FILE="${1:?usage: upload.sh <file> [title] [artist] [category]}"
TITLE="${2:-}"
ARTIST="${3:-}"
CATEGORY="${4:-}"

KEY="${KARAOKE_UPLOAD_KEY:-}"
if [ -z "$KEY" ] && [ -f "${HOME}/.config/openkaraoke/upload_key" ]; then
  KEY="$(cat "${HOME}/.config/openkaraoke/upload_key")"
fi
[ -n "$KEY" ] || { echo "set KARAOKE_UPLOAD_KEY (or put the key in ~/.config/openkaraoke/upload_key)" >&2; exit 2; }
[ -f "$FILE" ] || { echo "no such file: $FILE" >&2; exit 2; }

curl -sS -X POST "$BASE_URL/upload" \
  -H "X-Upload-Key: $KEY" \
  -F "file=@$FILE" \
  -F "title=$TITLE" \
  -F "artist=$ARTIST" \
  -F "category=$CATEGORY"
echo
