/**
 * OPENKaraoke catalog server.
 *
 * One Worker, one R2 bucket, three jobs:
 *
 *   1. `POST /upload`      — accept a karaoke file from anyone holding the
 *                            shared UPLOAD_KEY (no accounts, no OAuth, no
 *                            per-upload credentials: the key lives in the app
 *                            and in the browser page once and then just works).
 *   2. `GET  /index.json`  — the search index the app reads: one entry per
 *                            song with title/artist/category and its file URL.
 *   3. `GET  /files/<id>`  — serve the media itself, cached forever (ids are
 *                            unique, so the response is immutable).
 *
 * Guardrails, because "everyone can upload" without them lasts about a day:
 * shared key (bots without it get 401), extension whitelist, per-file size
 * cap, total-entry cap, sanitized server-generated ids (a filename can never
 * become a path), and a best-effort per-IP rate limit. `DELETE /files/<id>`
 * with the same key is the moderation hook.
 *
 * Known trade-off: index updates are read-modify-write, so two uploads in the
 * exact same millisecond could drop one index entry (the file itself is never
 * lost — the index is rebuildable from `files/`). With one primary uploader
 * this is theoretical; if it ever matters, move the index to a D1 table.
 */

export interface Env {
  KARAOKE_BUCKET: R2Bucket;
  /** Shared upload key — set with `wrangler secret put UPLOAD_KEY`. */
  UPLOAD_KEY: string;
}

interface IndexEntry {
  id: string;
  title: string;
  artist?: string;
  category?: string;
  /** Path relative to the server root, e.g. `/files/my-song-a1b2c3.mp3`. */
  file: string;
  ext: string;
  size: number;
  uploadedAt: string;
}

/** Hard ceiling per upload. Worker memory is finite; check Content-Length first. */
const MAX_FILE_BYTES = 80 * 1024 * 1024;
/** Index entries before new uploads are refused (10 GB free ÷ ~2 MB avg ≈ plenty). */
const MAX_ENTRIES = 4000;
/** Best-effort per-IP uploads per hour (per isolate; enough to blunt a flood). */
const RATE_LIMIT = 30;

const ALLOWED_EXT: Record<string, string> = {
  mp3: "audio/mpeg",
  mid: "audio/midi",
  kar: "audio/midi",
  m4a: "audio/mp4",
  ogg: "audio/ogg",
  oga: "audio/ogg",
  flac: "audio/flac",
  wav: "audio/wav",
  mp4: "video/mp4",
  webm: "video/webm",
  mkv: "video/x-matroska",
  lrc: "text/plain",
};

/* ---------------------------------------------------------------- helpers */

/** Constant-time key comparison — a timing side channel on the upload key
 *  would be an embarrassing way in. */
function keyMatches(a: string, b: string): boolean {
  const ab = new TextEncoder().encode(a);
  const bb = new TextEncoder().encode(b);
  let diff = ab.length ^ bb.length;
  const n = Math.max(ab.length, bb.length);
  for (let i = 0; i < n; i++) diff |= (ab[i] ?? 0) ^ (bb[i] ?? 0);
  return diff === 0;
}

function json(body: unknown, status = 200, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", ...headers },
  });
}

function cors(headers: Record<string, string> = {}): Record<string, string> {
  return {
    "access-control-allow-origin": "*",
    "access-control-allow-methods": "GET, POST, DELETE, OPTIONS",
    "access-control-allow-headers": "content-type, x-upload-key",
    ...headers,
  };
}

async function readIndex(env: Env): Promise<IndexEntry[]> {
  try {
    const obj = await env.KARAOKE_BUCKET.get("index.json");
    if (!obj) return [];
    const parsed = (await obj.json()) as IndexEntry[];
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

async function writeIndex(env: Env, entries: IndexEntry[]): Promise<void> {
  await env.KARAOKE_BUCKET.put("index.json", JSON.stringify(entries), {
    httpMetadata: { contentType: "application/json" },
  });
}

/** Server-generated id: slug + random suffix + real extension. Never derived
 *  straight from user input beyond the slug, so `../../etc` can't happen. */
function makeId(titleOrName: string, ext: string): string {
  const slug = titleOrName
    .toLowerCase()
    .replace(/\.[a-z0-9]+$/i, "")
    .replace(/[^a-z0-9]+/g, "-")
    .replace(/^-+|-+$/g, "")
    .slice(0, 60) || "song";
  const rand = Array.from(crypto.getRandomValues(new Uint8Array(3)))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
  return `${slug}-${rand}.${ext}`;
}

/** Best-effort per-IP throttle. Workers isolates don't share memory, so this
 *  is a speed bump against floods, not a security boundary — the key, the
 *  size cap and the entry cap are the real boundaries. */
const recentUploads = new Map<string, number[]>();
function rateLimited(ip: string): boolean {
  const now = Date.now();
  const windowStart = now - 60 * 60 * 1000;
  const hits = (recentUploads.get(ip) ?? []).filter((t) => t > windowStart);
  if (hits.length >= RATE_LIMIT) {
    recentUploads.set(ip, hits);
    return true;
  }
  hits.push(now);
  recentUploads.set(ip, hits);
  if (recentUploads.size > 5000) recentUploads.clear(); // isolate hygiene
  return false;
}

/* ------------------------------------------------------------ upload page */

const PAGE = `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>OPENKaraoke — upload songs</title>
<style>
  :root { color-scheme: dark; }
  body { font-family: system-ui, sans-serif; background:#101418; color:#e7edf3; margin:0; padding:1.5rem; }
  h1 { font-size:1.2rem; } h1 span { color:#00c39a; }
  .card { background:#171d24; border:1px solid #2a333d; border-radius:12px; padding:1.25rem; max-width:640px; margin:0 auto 1rem; }
  #drop { border:2px dashed #3a4653; border-radius:10px; padding:2rem; text-align:center; cursor:pointer; }
  #drop.hot { border-color:#00c39a; background:#12241f; }
  label { display:block; font-size:.8rem; color:#93a4b5; margin:.75rem 0 .2rem; }
  input, button { font-size:1rem; width:100%; box-sizing:border-box; border-radius:8px; border:1px solid #2a333d; background:#0d1116; color:#e7edf3; padding:.55rem .7rem; }
  button { background:#00c39a; color:#06231c; border:0; font-weight:600; cursor:pointer; margin-top:1rem; }
  button:disabled { opacity:.5; cursor:default; }
  #status { font-size:.9rem; margin-top:.75rem; min-height:1.2em; }
  ul { list-style:none; padding:0; } li { padding:.45rem 0; border-top:1px solid #232b33; font-size:.9rem; display:flex; gap:.5rem; align-items:center; flex-wrap:wrap; }
  li a { color:#7fd8ff; } .muted { color:#7d8ea0; font-size:.8rem; }
  .del { width:auto; background:#3a1d22; color:#ff8f9c; padding:.2rem .55rem; font-size:.8rem; }
</style>
</head>
<body>
<h1><span>OPENKaraoke</span> catalog upload</h1>
<div class="card">
  <label>Upload key (saved in this browser — no account, ever)</label>
  <input id="key" type="password" autocomplete="off" placeholder="paste the shared key once">
  <div id="drop">Drop a karaoke file here, or tap to choose<br><span class="muted">mp3 · mid · kar · m4a · ogg · flac · wav · mp4 · webm · mkv · lrc</span></div>
  <input id="file" type="file" hidden>
  <label>Title</label><input id="title" placeholder="read from the filename if empty">
  <label>Artist</label><input id="artist" placeholder="optional">
  <label>Category</label><input id="category" placeholder="OPM, Christmas, Worship…">
  <button id="go" disabled>Upload</button>
  <div id="status"></div>
</div>
<div class="card">
  <strong>Songs in the catalog</strong>
  <div id="count" class="muted"></div>
  <ul id="list"></ul>
</div>
<script>
const $ = (id) => document.getElementById(id);
let file = null;
$('key').value = localStorage.getItem('ok_upload_key') || '';
$('key').addEventListener('change', () => localStorage.setItem('ok_upload_key', $('key').value));
$('drop').addEventListener('click', () => $('file').click());
$('file').addEventListener('change', (e) => { file = e.target.files[0]; if (file) $('drop').textContent = file.name; $('go').disabled = false; });
['dragover','dragenter'].forEach(ev => $('drop').addEventListener(ev, e => { e.preventDefault(); $('drop').classList.add('hot'); }));
['dragleave','drop'].forEach(ev => $('drop').addEventListener(ev, e => { e.preventDefault(); $('drop').classList.remove('hot'); }));
$('drop').addEventListener('drop', e => { file = e.dataTransfer.files[0]; if (file) { $('drop').textContent = file.name; $('go').disabled = false; } });
async function refresh() {
  const res = await fetch('/index.json'); const entries = await res.json();
  $('count').textContent = entries.length + ' song(s)';
  $('list').innerHTML = entries.slice().reverse().map(e =>
    '<li><a href="' + e.file + '" target="_blank">▶</a> <strong>' + esc(e.title) + '</strong>' +
    (e.artist ? ' <span class="muted">' + esc(e.artist) + '</span>' : '') +
    ' <span class="muted">' + e.ext + ' · ' + Math.round(e.size/1024) + ' KB</span>' +
    ' <button class="del" data-id="' + e.id + '">delete</button></li>').join('');
  document.querySelectorAll('.del').forEach(b => b.addEventListener('click', async () => {
    if (!confirm('Delete this song?')) return;
    const r = await fetch('/files/' + b.dataset.id, { method:'DELETE', headers:{'X-Upload-Key': $('key').value} });
    if (r.ok) refresh(); else alert('Delete failed: ' + (await r.json()).error);
  }));
}
function esc(s){ return String(s).replace(/[&<>"]/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c])); }
$('go').addEventListener('click', async () => {
  if (!file) return;
  const key = $('key').value.trim();
  if (!key) { $('status').textContent = 'Paste the upload key first.'; return; }
  localStorage.setItem('ok_upload_key', key);
  $('go').disabled = true; $('status').textContent = 'Uploading…';
  const fd = new FormData();
  fd.append('file', file);
  fd.append('title', $('title').value);
  fd.append('artist', $('artist').value);
  fd.append('category', $('category').value);
  try {
    const r = await fetch('/upload', { method:'POST', headers:{'X-Upload-Key': key}, body: fd });
    const body = await r.json();
    if (!r.ok) throw new Error(body.error || r.status);
    $('status').textContent = 'Uploaded: ' + body.entry.file;
    file = null; $('file').value = ''; $('drop').textContent = 'Drop a karaoke file here, or tap to choose';
    $('go').disabled = true; $('title').value = $('artist').value = $('category').value = '';
    refresh();
  } catch (e) { $('status').textContent = 'Failed: ' + e.message; $('go').disabled = false; }
});
refresh();
</script>
</body>
</html>`;

/* ---------------------------------------------------------------- router */

export default {
  async fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
    const url = new URL(request.url);
    const path = url.pathname;

    if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: cors() });

    // Upload page — same origin as the API, so the browser never sees CORS.
    if (request.method === "GET" && (path === "/" || path === "/index.html")) {
      return new Response(PAGE, { headers: cors({ "content-type": "text/html; charset=utf-8" }) });
    }

    if (request.method === "GET" && path === "/health") {
      return json({ ok: true }, 200, cors());
    }

    // The search index. Short cache so a fresh upload shows up quickly, but a
    // party of guests polling it doesn't hammer the bucket.
    if (request.method === "GET" && path === "/index.json") {
      const entries = await readIndex(env);
      return json(entries, 200, cors({ "cache-control": "public, max-age=60" }));
    }

    // Serve a song. Ids are unique and immutable, so cache aggressively —
    // this is what keeps a party's repeated plays inside the free read quota.
    if ((request.method === "GET" || request.method === "HEAD") && path.startsWith("/files/")) {
      const id = path.slice("/files/".length);
      if (!/^[a-z0-9-]+\.[a-z0-9]+$/.test(id)) return json({ error: "bad id" }, 400, cors());
      const obj = await env.KARAOKE_BUCKET.get(`files/${id}`);
      if (!obj) return json({ error: "not found" }, 404, cors());
      const ext = id.split(".").pop() ?? "";
      const headers = cors({
        "content-type": ALLOWED_EXT[ext] ?? "application/octet-stream",
        "cache-control": "public, max-age=31536000, immutable",
        "content-length": String(obj.size),
      });
      // HEAD carries the same headers as GET with no body — link checkers and
      // `curl -I` use it, and a 404 here would look like a broken catalog.
      return new Response(request.method === "HEAD" ? null : obj.body, { headers });
    }

    // Delete (moderation) — same key as upload.
    if (request.method === "DELETE" && path.startsWith("/files/")) {
      if (!authorized(request, env)) return json({ error: "bad upload key" }, 401, cors());
      const id = path.slice("/files/".length);
      if (!/^[a-z0-9-]+\.[a-z0-9]+$/.test(id)) return json({ error: "bad id" }, 400, cors());
      await env.KARAOKE_BUCKET.delete(`files/${id}`);
      const entries = (await readIndex(env)).filter((e) => e.id !== id);
      await writeIndex(env, entries);
      return json({ ok: true }, 200, cors());
    }

    // Upload.
    if (request.method === "POST" && path === "/upload") {
      if (!authorized(request, env)) return json({ error: "bad upload key" }, 401, cors());

      const ip = request.headers.get("cf-connecting-ip") ?? "unknown";
      if (rateLimited(ip)) return json({ error: "too many uploads, try later" }, 429, cors());

      // Check the size from the header *before* buffering: a Worker holds the
      // whole body in memory, so an unchecked upload is a memory-exhaustion
      // vector. Content-Length includes multipart overhead, hence the +1 MB.
      const declared = Number(request.headers.get("content-length") ?? 0);
      if (!declared || declared > MAX_FILE_BYTES + 1024 * 1024) {
        return json({ error: `file too large (limit ${Math.round(MAX_FILE_BYTES / 1024 / 1024)} MB)` }, 413, cors());
      }

      let form: FormData;
      try {
        form = await request.formData();
      } catch {
        return json({ error: "expected multipart/form-data" }, 400, cors());
      }
      const file = form.get("file");
      if (!(file instanceof File) || file.size === 0) {
        return json({ error: "missing file" }, 400, cors());
      }
      if (file.size > MAX_FILE_BYTES) return json({ error: "file too large" }, 413, cors());

      const name = file.name || "song";
      const ext = (name.includes(".") ? name.split(".").pop() ?? "" : "").toLowerCase();
      const contentType = ALLOWED_EXT[ext];
      if (!contentType) {
        return json({ error: `unsupported type .${ext || "?"} — allowed: ${Object.keys(ALLOWED_EXT).join(", ")}` }, 415, cors());
      }

      const entries = await readIndex(env);
      if (entries.length >= MAX_ENTRIES) {
        return json({ error: "catalog is full" }, 507, cors());
      }

      const title = String(form.get("title") ?? "").trim().slice(0, 200) || name.replace(/\.[a-z0-9]+$/i, "");
      const artist = String(form.get("artist") ?? "").trim().slice(0, 200) || undefined;
      const category = String(form.get("category") ?? "").trim().slice(0, 80) || undefined;
      const id = makeId(title, ext);

      const buf = await file.arrayBuffer();
      await env.KARAOKE_BUCKET.put(`files/${id}`, buf, {
        httpMetadata: { contentType },
      });

      const entry: IndexEntry = {
        id,
        title,
        artist,
        category,
        file: `/files/${id}`,
        ext,
        size: buf.byteLength,
        uploadedAt: new Date().toISOString(),
      };
      entries.push(entry);
      await writeIndex(env, entries);

      return json({ ok: true, entry }, 201, cors());
    }

    return json({ error: "not found" }, 404, cors());
  },
} satisfies ExportedHandler<Env>;

function authorized(request: Request, env: Env): boolean {
  const supplied = request.headers.get("x-upload-key") ?? "";
  return supplied.length > 0 && keyMatches(supplied, env.UPLOAD_KEY);
}
