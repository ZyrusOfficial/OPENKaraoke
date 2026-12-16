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

## Set it up — detailed walkthrough (one time, ~20 minutes)

Nothing here needs a card for the account itself, and nothing after this
walkthrough ever needs a login again. Follow the letters in order.

### A. Cloudflare account + bucket (5 min)

1. Go to <https://dash.cloudflare.com/sign-up> and create the account
   (email + password, verify the email). No card to sign up.
2. In the left sidebar click **R2 Object Storage** → **Get started** /
   **Create bucket**.
   * **Name:** `openkaraoke-catalog` (or anything — just remember it).
   * **Location:** *Automatic*, or the region nearest your party
     (e.g. APAC/Singapore for the Philippines).
   * **Storage class:** Standard → **Create bucket**.
   * Cloudflare may ask you to **add a payment method before enabling R2**.
     That is an identity check; the free tier (10 GB, 1M writes, 10M reads,
     $0 downloads) still bills **$0**. If you refuse cards entirely, stop
     here and we switch to the self-hosted plan instead.

### B. Install Node.js (5 min)

3. Download the **LTS** installer from <https://nodejs.org> and run it
   (next → next → finish; it bundles everything, including `npm`).
4. Open a terminal and check:
   * **Windows:** Start → type `PowerShell` → open it.
   * **Mac:** Spotlight → `Terminal`.

   ```bash
   node -v      # any v18 or newer is fine
   ```

### C. Get the code and deploy (10 min)

5. Get this repository onto the machine — either

   ```bash
   git clone https://github.com/ZyrusOfficial/OPENKaraoke.git
   cd OPENKaraoke/server
   ```

   or GitHub → **Code** → **Download ZIP**, unzip it, and
   `cd OPENKaraoke/server` in the terminal.

6. Install the deployment tool (takes ~30 s the first time):

   ```bash
   npm install
   ```

7. Open `wrangler.toml` in any text editor and make `bucket_name` match
   **exactly** the bucket name from step 2:

   ```toml
   bucket_name = "openkaraoke-catalog"
   ```

8. Authorize the tool once (opens your browser, click **Allow**; if it only
   prints a URL, open that yourself):

   ```bash
   npx wrangler login
   ```

9. Make your upload key — any long random string you won't mind being the
   "password" for uploads. In a terminal:

   ```bash
   openssl rand -hex 32        # Mac / Linux / Git-Bash on Windows
   ```

   (No openssl? Use any password generator and copy a ~40+ character string.)

10. Register it with Cloudflare — it prompts `Enter a secret value:`; paste
    the key (input is hidden) and press Enter:

    ```bash
    npx wrangler secret put UPLOAD_KEY
    ```

    **Save that key in a password manager now** — it is the only copy.

11. Deploy:

    ```bash
    npx wrangler deploy
    ```

    The first run may ask you to pick a `*.workers.dev` subdomain.
    It ends with a line like:

    ```
    Deployed openkaraoke-catalog triggers (https://openkaraoke-catalog.yourname.workers.dev)
    ```

    **Copy that URL** — it is your server's address.

### D. Test it (2 min)

12. Open the URL in a browser: you should see **“OPENKaraoke catalog
    upload”**.
13. Paste your key into the first box (it is remembered in that browser
    only), drop a small `.mp3`, press **Upload**. It appears in the list —
    tap **▶** to play it. That's the whole system working.

### E. Hand it to the agent (so I can upload for you)

14. In your copy of the repo, create two small files (both are listed in
    `server/.gitignore`, so they are **never committed and never sent to
    GitHub**):

    * `server/.base_url` — one line: the URL from step 11
    * `server/.upload_key` — one line: the key from step 9

15. Put the song files anywhere in the workspace (e.g. a `songs/` folder).
16. Tell me *“catalog is set up, songs are in songs/”* — from then on I run
    `bash server/upload.sh "songs/anything.mp3" "Title" "Artist" "OPM"`
    per file, reading the URL and key straight from those two files. You
    never have to paste the key into chat, and you can delete the files
    any time to cut my access.

### F. Uploading yourself, any time

* **Browser:** open your URL → drop files. Nothing else — no login ever
  again on that browser.
* **Terminal:**

  ```bash
  bash server/upload.sh "My Song.mp3" "My Song" "Artist" "OPM"
  ```

  With the two files from step E in place this just works; otherwise set
  `KARAOKE_BASE_URL` and `KARAOKE_UPLOAD_KEY` in your environment, or put
  the key in `~/.config/openkaraoke/upload_key`.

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
