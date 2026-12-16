# OPENKaraoke catalog setup + upload - Windows, one command.
#
#   powershell -NoProfile -ExecutionPolicy Bypass -Command "[Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12; iex (irm 'https://raw.githubusercontent.com/ZyrusOfficial/OPENKaraoke/arena/f6ebd6a6-openkaraoke/tools/setup-catalog.ps1')"
#
# What it does, in order:
#   1. makes sure git is installed (installs it with winget if missing)
#   2. clones (or updates) the OPENKaraoke repo into %USERPROFILE%\OPENKaraoke
#   3. prepares the catalog-inbox branch and the inbox\ folder
#   4. checks the upload pipeline is live, then validates your files
#   5. commits and pushes them - the GitHub runner does the rest
#      (uploads the files to the "catalog" release and rebuilds index.json)
#
# Re-run any time; it is safe and idempotent. Every failure prints what is
# wrong and how to fix it. Set OPENKARAOKE_DRYRUN=1 to prepare everything
# without pushing. No param() block on purpose: the script is delivered via
# `iex (irm <raw url>)`, which cannot pass arguments. ASCII-only on purpose:
# Windows PowerShell 5.1 reads .ps1 files as ANSI unless they have a BOM.

$ErrorActionPreference = 'Stop'
$DryRun = ($env:OPENKARAOKE_DRYRUN -eq '1')
$Repo   = 'ZyrusOfficial/OPENKaraoke'
$Root   = if ($env:USERPROFILE) { $env:USERPROFILE } else { $HOME }
$Work   = Join-Path $Root 'OPENKaraoke'

function Say ([string]$m, [string]$c = 'Gray') { Write-Host $m -ForegroundColor $c }
function OK  ([string]$m) { Say ('[OK] ' + $m) 'Green' }
function Warn ([string]$m) { Say ('[!] ' + $m) 'Yellow' }
function Fail ([string]$m) { Write-Host ''; Say ('ERROR: ' + $m) 'Red'; throw $m }

# --- 1) git ---------------------------------------------------------------
Say '=== OPENKaraoke catalog setup ===' 'Cyan'
if (-not (Get-Command git -ErrorAction SilentlyContinue)) {
    Warn 'git not found - installing it with winget (Windows 10/11)...'
    if (-not (Get-Command winget -ErrorAction SilentlyContinue)) {
        Fail 'git and winget are both missing. Install git manually from https://git-scm.com/download/win and re-run this command.'
    }
    winget install --id Git.Git -e --source winget --accept-package-agreements --accept-source-agreements
    $env:Path = [Environment]::GetEnvironmentVariable('Path', 'Machine') + ';' + [Environment]::GetEnvironmentVariable('Path', 'User')
    if (-not (Get-Command git -ErrorAction SilentlyContinue)) {
        Fail 'git was installed but is not in PATH - close this window, open a fresh PowerShell, and re-run the command.'
    }
}
OK (git --version)

# --- 2) GitHub reachable --------------------------------------------------
$probe = git ls-remote --heads ("https://github.com/$Repo.git") main 2>&1 | Out-String
if ($LASTEXITCODE -ne 0) { Fail ('cannot reach github.com - check internet/proxy/firewall, then re-run.' + "`n" + $probe.Trim()) }
OK 'github.com reachable'

# --- 3) clone or update ---------------------------------------------------
$origin = "https://github.com/$Repo.git"
if (Test-Path (Join-Path $Work '.git')) {
    $url = git -C $Work remote get-url origin 2>&1 | Out-String
    if ($url -notlike "*$Repo*") { Fail ("'$Work' is a git repo but not the $Repo clone - rename/move that folder, then re-run.") }
    OK ('updating existing clone at ' + $Work)
    $null = git -C $Work fetch origin --prune 2>&1 | Out-String
    if ($LASTEXITCODE -ne 0) { Fail 'git fetch failed - check network/proxy and re-run.' }
} else {
    if (Test-Path $Work) {
        $stuff = @(Get-ChildItem -LiteralPath $Work -Force -ErrorAction SilentlyContinue)
        if ($stuff.Count -gt 0) { Fail ("'$Work' exists but is not a git clone - move/rename that folder, then re-run.") }
    }
    OK ('cloning into ' + $Work + ' ...')
    $null = git clone $origin $Work 2>&1 | Out-String
    if ($LASTEXITCODE -ne 0) { Fail 'clone failed - check network and re-run.' }
}

# --- 4) commit identity (repo-local only, never touches global config) ----
if (-not (git -C $Work config user.name))  { git -C $Work config user.name 'openkaraoke-uploader' | Out-Null }
if (-not (git -C $Work config user.email)) { git -C $Work config user.email 'uploader@openkaraoke.local' | Out-Null }

# --- 5) keep any files already sitting in inbox safe across branch ops ----
$Inbox = Join-Path $Work 'inbox'
$Keep = $null
if (Test-Path $Inbox) {
    try {
        $Keep = Join-Path ([IO.Path]::GetTempPath()) ('openkaraoke-inbox-' + [Guid]::NewGuid().ToString('N'))
        New-Item -ItemType Directory -Path $Keep -Force | Out-Null
        Get-ChildItem -LiteralPath $Inbox -Force | Copy-Item -Destination $Keep -Recurse -Force
    } catch { Fail ('could not read the files in ' + $Inbox + ' - close any program using them (OneDrive/antivirus locks) and re-run.' + "`n" + $_.Exception.Message) }
}

# --- 6) branch: prefer the remote catalog-inbox, else fresh from main -----
$base = 'origin/main'
$null = git -C $Work rev-parse --verify --quiet origin/catalog-inbox 2>&1 | Out-Null
if ($LASTEXITCODE -eq 0) { $base = 'origin/catalog-inbox' }
$null = git -C $Work checkout -B catalog-inbox $base 2>&1 | Out-String
if ($LASTEXITCODE -ne 0) { Fail ('could not create branch catalog-inbox - if ' + $Work + ' has local edits, move them aside and re-run.') }
OK ('branch catalog-inbox ready (based on ' + $base + ')')

# --- 7) restore protected files, ensure inbox exists ---------------------
if ($Keep) {
    New-Item -ItemType Directory -Path $Inbox -Force | Out-Null
    Get-ChildItem -LiteralPath $Keep -Force | Copy-Item -Destination $Inbox -Recurse -Force
}
New-Item -ItemType Directory -Path $Inbox -Force | Out-Null

# --- 8) pipeline live on main? (the ingest workflow must be merged) ------
$null = git -C $Work cat-file -e 'origin/main:.github/workflows/catalog-inbox.yml' 2>&1 | Out-Null
if ($LASTEXITCODE -ne 0) {
    $msg = 'the catalog upload pipeline is not live on main yet - PR #3 must be merged first: https://github.com/' + $Repo + '/pull/3'
    if ($DryRun) { Warn ($msg + ' (continuing: dry run)') } else { Fail ($msg + "`nYour files stay safe in " + $Inbox + ' - merge PR #3, then re-run this command.') }
} else { OK 'catalog pipeline live on main' }

# --- 9) storage release exists? ------------------------------------------
try {
    $r = Invoke-WebRequest -Uri ('https://github.com/' + $Repo + '/releases/tag/catalog') -Method Head -UseBasicParsing -TimeoutSec 20
    $releaseOk = ($r.StatusCode -eq 200)
} catch { $releaseOk = $false }
if (-not $releaseOk) {
    $msg = "the 'catalog' release (the song storage) is missing"
    if ($DryRun) { Warn ($msg + ' (continuing: dry run)') } else { Fail ($msg + ' - ask your agent to recreate it, then re-run.') }
} else { OK "release 'catalog' exists" }

# --- 10) collect and validate songs --------------------------------------
$files = @(Get-ChildItem -LiteralPath $Inbox -Recurse -File -Force | Where-Object { $_.Name -notlike '.*' })
if ($files.Count -eq 0) {
    Say ''
    Say 'No songs found yet.' 'Yellow'
    Say ('Copy your song files into:  ' + $Inbox)
    Say '  naming:  "Artist - Title.mp3"   (mp3 / ogg / wav / flac / mid / midi / kar)'
    Say 'then run this same command again.'
    return
}
$tooBig = @($files | Where-Object { $_.Length -gt 2GB })
if ($tooBig.Count -gt 0) { Fail ("over GitHub's 2GB per-file limit: " + (($tooBig | ForEach-Object { $_.Name }) -join ', ')) }
$noSep = @($files | Where-Object { $_.BaseName -notlike '* - *' })
if ($noSep.Count -gt 0) { Warn ('no "Artist - Title" in: ' + (($noSep | ForEach-Object { $_.Name }) -join ', ') + ' - title will be the whole file name') }
Say ('found {0} file(s) in inbox' -f $files.Count) 'Cyan'

# --- 11) stage + commit ---------------------------------------------------
$null = git -C $Work add -A -- inbox 2>&1 | Out-String
if ($LASTEXITCODE -ne 0) { Fail 'git add failed (see output above).' }
$staged = git -C $Work diff --cached --name-only 2>&1 | Out-String
if (-not $staged.Trim()) {
    Say 'Nothing new to upload - inbox matches the last push.' 'Yellow'
    return
}
$cmsg = 'Upload {0} file(s) to the catalog ({1:yyyy-MM-dd HH:mm})' -f $files.Count, (Get-Date)
$null = git -C $Work commit -m $cmsg 2>&1 | Out-String
if ($LASTEXITCODE -ne 0) { Fail 'git commit failed (see output above).' }
OK 'committed locally'

# --- 12) push -------------------------------------------------------------
if ($DryRun) {
    Warn 'DRY-RUN: prepared locally, nothing was pushed.'
    Say 'Would push branch catalog-inbox to github.com; the runner then uploads the files and rebuilds index.json.'
    return
}
Say ''
Say 'A browser window may open the first time to authorize git - sign in with your GitHub account.' 'Yellow'
$push = git -C $Work push origin catalog-inbox 2>&1 | Out-String
if ($LASTEXITCODE -ne 0) {
    Warn 'push rejected - syncing with the remote branch and retrying once...'
    $null = git -C $Work fetch origin --prune 2>&1 | Out-Null
    $null = git -C $Work rev-parse --verify --quiet origin/catalog-inbox 2>&1 | Out-Null
    if ($LASTEXITCODE -eq 0) {
        $null = git -C $Work rebase origin/catalog-inbox 2>&1 | Out-String
        if ($LASTEXITCODE -ne 0) { $null = git -C $Work rebase --abort 2>&1 | Out-Null; Fail ('push failed and auto-sync did not help:' + "`n" + $push) }
    }
    $push = git -C $Work push origin catalog-inbox 2>&1 | Out-String
    if ($LASTEXITCODE -ne 0) {
        Fail ('git push failed:' + "`n" + $push + "`nTroubleshooting: run  git -C `"" + $Work + '`" push origin catalog-inbox  and follow any sign-in prompts; behind a proxy, set git http.proxy.')
    }
}

# --- 13) done -------------------------------------------------------------
Say ''
OK ('pushed {0} file(s) to branch catalog-inbox' -f $files.Count)
Say ('Next: watch the upload run -> https://github.com/' + $Repo + '/actions/workflows/catalog-inbox.yml') 'Cyan'
Say '  - the runner adds the files to the "catalog" release, rebuilds index.json, deletes the branch (~1 min)'
Say ('  - songs appear at: https://github.com/' + $Repo + '/releases/tag/catalog')
Say 'Re-run this command any time to upload more.'
