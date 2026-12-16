#!/usr/bin/env bash
# Upload one karaoke file to the catalog server — no login, just the key.
#
#   bash upload.sh song.mp3 "My Song" "Artist" "OPM"
#
# Configuration is looked up in this order (first hit wins):
#   1. environment:   KARAOKE_BASE_URL, KARAOKE_UPLOAD_KEY
#   2. this folder:   server/.base_url   (just the URL, one line)
#                     server/.upload_key (just the key, one line)
#                     — both gitignored, so the URL+key never leave this machine
#   3. home:          ~/.config/openkaraoke/upload_key
#
# With .base_url and .upload_key in place, plain `bash upload.sh file.mp3`
# works with zero environment — which is also how the agent uploads songs
# you drop into the workspace.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"

BASE_URL="${KARAOKE_BASE_URL:-}"
if [ -z "$BASE_URL" ] && [ -f "$HERE/.base_url" ]; then
  BASE_URL="$(tr -d '[:space:]' < "$HERE/.base_url")"
fi
BASE_URL="${BASE_URL:-https://openkaraoke-catalog.<your-subdomain>.workers.dev}"

FILE="${1:?usage: upload.sh <file> [title] [artist] [category]}"
TITLE="${2:-}"
ARTIST="${3:-}"
CATEGORY="${4:-}"

KEY="${KARAOKE_UPLOAD_KEY:-}"
if [ -z "$KEY" ] && [ -f "$HERE/.upload_key" ]; then
  KEY="$(tr -d '[:space:]' < "$HERE/.upload_key")"
fi
if [ -z "$KEY" ] && [ -f "${HOME}/.config/openkaraoke/upload_key" ]; then
  KEY="$(tr -d '[:space:]' < "${HOME}/.config/openkaraoke/upload_key")"
fi
[ -n "$KEY" ] || { echo "no upload key: set KARAOKE_UPLOAD_KEY, or create $HERE/.upload_key (or ~/.config/openkaraoke/upload_key)" >&2; exit 2; }
[ -f "$FILE" ] || { echo "no such file: $FILE" >&2; exit 2; }
case "$BASE_URL" in
  *"<your-subdomain>"*) echo "server URL not set: put it in $HERE/.base_url or KARAOKE_BASE_URL" >&2; exit 2 ;;
esac

curl -sS -X POST "$BASE_URL/upload" \
  -H "X-Upload-Key: $KEY" \
  -F "file=@$FILE" \
  -F "title=$TITLE" \
  -F "artist=$ARTIST" \
  -F "category=$CATEGORY"
echo
