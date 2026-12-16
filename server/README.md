# OPENKaraoke catalog server (Cloudflare R2 + Worker)

Serves the indexed, on-demand song catalog described in
[`docs/KARA_OKAY_REVIEW.md` §5](../docs/KARA_OKAY_REVIEW.md):

```
GET  /               → drag-and-drop upload page (key saved in the browser, no accounts)
GET  /index.json     → the search index: title, artist, category, file URL per song
GET  /files/<id>     → the song itself (cached forever, served free)
POST /upload         → multipart upload, requires X-Upload-Key
DELETE /files/<id>   → remove a song (moderation), same key
GET  /health         → { ok: true }
```

**Free** (Cloudflare's free tier, verified Dec 2026): 10 GB storage,
1 million writes + 10 million reads per month, and **egress — downloads — is
$0 always**, not just within the tier. 10 GB ≈ 2,000 karaoke MP3s, or tens of
thousands of MIDI/KAR files.

## Deploy (one time, ~10 minutes)

1. Create a free account at <https://dash.cloudflare.com> (no card).
2. **R2 → Create bucket** — e.g. `openkaraoke-catalog`. Enabling R2 may ask
   for a payment method on file; the free tier still bills $0.
3. Edit `wrangler.toml` and set `bucket_name` to your bucket's name.
4. From this directory:

   ```bash
   npm install --no-fund --no-audit
   npx wrangler login                       # one-time browser auth
   npx wrangler secret put UPLOAD_KEY        # paste a strong key, e.g.:
                                             #   openssl rand -hex 32
   npx wrangler deploy
   ```

5. Note the URL wrangler prints — `https://openkaraoke-catalog.<you>.workers.dev`
   — and put it in `upload.sh` (`KARAOKE_BASE_URL`) and in the app's catalog
   settings later.

## Uploading (no credentials per upload, ever)

* **Browser:** open `/` on your deployed URL, paste the key once (it is saved
  in that browser), then drag & drop. That's the whole login flow — there is
  no account system to re-authenticate into.
* **Command line / scripts / agent:**

  ```bash
  export KARAOKE_UPLOAD_KEY=...             # or: ~/.config/openkaraoke/upload_key
  export KARAOKE_BASE_URL=https://...       # once, in your shell profile
  bash upload.sh "My Song.mp3" "My Song" "Artist" "OPM"
  ```

## Local development

```bash
cp .dev.vars.example .dev.vars   # set a local key
npx wrangler dev                  # http://localhost:8787, R2 simulated locally
```

## Guardrails (why an open upload is safe-ish)

| Control | Value |
| --- | --- |
| Shared key (`X-Upload-Key`), constant-time compare | required for upload & delete |
| Extension whitelist | mp3, mid, kar, m4a, ogg, flac, wav, mp4, webm, mkv, lrc |
| Per-file size cap | 80 MB (checked from `Content-Length` *before* buffering) |
| Catalog entry cap | 4,000 songs |
| Per-IP rate limit | 30 uploads/hour (best-effort per isolate) |
| Ids | server-generated (`slug-random.ext`) — a filename can never become a path |
| Moderation | `DELETE /files/<id>` with the same key |

**Honest notes:** the index update is read-modify-write, so two simultaneous
uploads in the same millisecond could lose one *index* entry (the file itself
stays; the index is rebuildable). And a shared key means anyone you give the
app/page to can upload — keep the key to people you trust, and only host files
you have the right to redistribute.
