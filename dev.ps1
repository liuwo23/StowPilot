#Requires -Version 5.1
<#
  Tauri dev launcher with stale-process cleanup.

  Why this exists:
    - A leftover zhuanggui-tauri.exe locks zhuanggui_tauri_lib.dll, so cargo
      incremental builds fail with "os error 32" and start from scratch.
    - A leftover Vite process holds port 1420, so the new dev server cannot start.

  Usage:
    .\dev.ps1              clean up + start tauri dev
    .\dev.ps1 -NoClean     skip cleanup
    .\dev.ps1 -WebOnly     start Vite only (browser debug, no Rust build)

  Notes:
    - ASCII-only log output: Windows PowerShell + various terminals disagree on
      encoding, so plain ASCII is the safest choice for a shared team script.
    - Only kills processes belonging to THIS project; other apps are left alone.
#>
param(
  [switch]$NoClean,
  [switch]$WebOnly
)

$ErrorActionPreference = 'Stop'
$PROJECT_DIR = Split-Path -Parent $MyInvocation.MyCommand.Path
$APP_EXE = Join-Path $PROJECT_DIR 'src-tauri\target\debug\zhuanggui-tauri.exe'
$DEV_PORT = 1420

function Write-Step($msg)  { Write-Host "[dev]  $msg" -ForegroundColor Cyan }
function Write-Ok($msg)    { Write-Host "[ ok ] $msg" -ForegroundColor Green }
function Write-Warn2($msg) { Write-Host "[warn] $msg" -ForegroundColor Yellow }

Set-Location $PROJECT_DIR

# ---------- 1. Clean up stale processes ----------
if (-not $NoClean) {
  Write-Step 'Checking stale processes...'

  # (a) This project's desktop app, matched by exact executable path
  $appProcs = @(Get-Process -Name 'zhuanggui-tauri' -ErrorAction SilentlyContinue |
                Where-Object { $_.Path -and $_.Path -eq $APP_EXE })
  foreach ($p in $appProcs) {
    Write-Warn2 "Closing stale app PID=$($p.Id)"
    $null = $p.CloseMainWindow()
    if (-not $p.WaitForExit(5000)) {
      Write-Warn2 "Graceful close timed out; force-killing PID=$($p.Id)"
      Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue
    }
  }
  if ($appProcs.Count -eq 0) { Write-Ok 'No stale app process' }

  # (a2) Stale build/dev processes belonging to THIS project.
  #      cargo/rustc hold target\debug\deps and cause "os error 32" on rebuild;
  #      tauri CLI / vite node processes can outlive the dev session.
  $projPattern = [regex]::Escape($PROJECT_DIR)
  $devProcs = @(Get-CimInstance Win32_Process -ErrorAction SilentlyContinue | Where-Object {
    if (-not $_.CommandLine -or $_.CommandLine -notmatch $projPattern) { return $false }
    if ($_.Name -match '^(cargo|rustc)\.exe$') { return $true }
    if ($_.Name -eq 'node.exe' -and $_.CommandLine -match 'tauri(\.js)?\s+dev|vite') { return $true }
    return $false
  })
  foreach ($p in $devProcs) {
    Write-Warn2 "Stopping stale build/dev PID=$($p.ProcessId) ($($p.Name))"
    Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue
  }
  if ($devProcs.Count -eq 0) { Write-Ok 'No stale build/dev processes' }

  # (b) Process holding port 1420 (Vite / WebView)
  $conns = @(Get-NetTCPConnection -LocalPort $DEV_PORT -State Listen -ErrorAction SilentlyContinue)
  foreach ($c in $conns) {
    $ownerId = $c.OwningProcess
    $owner = Get-Process -Id $ownerId -ErrorAction SilentlyContinue
    if ($owner) {
      if ($owner.ProcessName -match 'node|msedgewebview2|zhuanggui') {
        Write-Warn2 "Releasing port ${DEV_PORT}: killing PID=$ownerId ($($owner.ProcessName))"
        Stop-Process -Id $ownerId -Force -ErrorAction SilentlyContinue
      } else {
        Write-Warn2 "Port $DEV_PORT held by unrelated PID=$ownerId ($($owner.ProcessName)); skipped - check manually"
      }
    }
  }

  # (c) Wait until resources are actually released (max 10s)
  $deadline = (Get-Date).AddSeconds(10)
  while ((Get-Date) -lt $deadline) {
    $stillApp = @(Get-Process -Name 'zhuanggui-tauri' -ErrorAction SilentlyContinue |
                  Where-Object { $_.Path -and $_.Path -eq $APP_EXE }).Count
    $stillPort = @(Get-NetTCPConnection -LocalPort $DEV_PORT -State Listen -ErrorAction SilentlyContinue).Count
    if ($stillApp -eq 0 -and $stillPort -eq 0) { break }
    Start-Sleep -Milliseconds 500
  }

  # (c2) Temp archives left behind by failed/interrupted rustc builds.
  #      These are the ".tmp*.temp-archive" dirs in the "failed to build archive"
  #      error; rustc cannot reuse them and they block the next build.
  $depsDir = Join-Path $PROJECT_DIR 'src-tauri\target\debug\deps'
  if (Test-Path -LiteralPath $depsDir) {
    $temps = @(Get-ChildItem -LiteralPath $depsDir -Force -Directory -ErrorAction SilentlyContinue |
               Where-Object { $_.Name -like '.tmp*.temp-archive' })
    foreach ($t in $temps) {
      try {
        Remove-Item -LiteralPath $t.FullName -Recurse -Force -ErrorAction Stop
        Write-Warn2 "Removed stale temp archive $($t.Name)"
      } catch {
        Write-Warn2 "Could not remove $($t.Name): $($_.Exception.Message)"
      }
    }
    if ($temps.Count -eq 0) { Write-Ok 'No stale temp archives' }
  }

  $finalApp = @(Get-Process -Name 'zhuanggui-tauri' -ErrorAction SilentlyContinue |
                Where-Object { $_.Path -and $_.Path -eq $APP_EXE }).Count
  $finalPort = @(Get-NetTCPConnection -LocalPort $DEV_PORT -State Listen -ErrorAction SilentlyContinue).Count
  if ($finalApp -gt 0 -or $finalPort -gt 0) {
    Write-Warn2 "Cleanup incomplete: app=$finalApp, port=$finalPort. Starting anyway."
  } else {
    Write-Ok 'Stale processes and port released'
  }
} else {
  Write-Step 'Skipping cleanup (-NoClean)'
}

# ---------- 2. Start ----------
if ($WebOnly) {
  Write-Step 'Starting Vite browser debug (http://localhost:1420)'
  & npm run dev
} else {
  Write-Step 'Starting Tauri dev (first build ~12 min; incremental ~30-60s)'
  & npm run tauri dev
}

$code = $LASTEXITCODE
if ($code -ne 0) { Write-Warn2 "Exit code: $code" }
exit $code