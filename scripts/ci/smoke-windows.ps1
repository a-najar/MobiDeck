<#
.SYNOPSIS
  Headless smoke test of a packaged MobiDeck companion on Windows (CI, phase 7).

.DESCRIPTION
  pwsh scripts/ci/smoke-windows.ps1 -Exe "desktopApp/build/packaging/main/app/MobiDeck Beta/MobiDeck Beta.exe" [-Port 7799] [-RequirePairing]

  Starts <Exe> --headless start --port <Port> --no-os with a temp MOBIDECK_HOME and free
  MOBIDECK_CAMERA_PORT / MOBIDECK_WEBCAM_HTTP_PORT, stdout and stderr redirected to files in that
  home, and runs scripts/ci/smoke-client.mjs against the port. The launcher is a GUI exe (no
  console), so the client polls the port instead of waiting for "listening"; the pairing code is read
  from the redirected stdout when the launcher writes it there (else the pairing checks are skipped,
  or fail with -RequirePairing, which CI passes). Watches the app's child processes every 0.2 s while
  the client runs; then stops the app (Stop-Process) and fails if it had already exited or if it ever
  started powershell.exe (--no-os keeps every OS edge off).
  Never uses port 7710, the real %USERPROFILE%\.mobideck, an installer, elevation or the registry.
  Exits 0 when every check passed, 1 otherwise, 2 on bad usage.
#>
param(
  [Parameter(Mandatory = $true)][string]$Exe,
  [int]$Port = 7799,
  [switch]$RequirePairing,
  [int]$TimeoutMs = 120000
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $false # node's exit code is checked by hand

if ($Port -eq 7710) { Write-Error 'smoke: never port 7710 (the installed MobiDeck)'; exit 2 }
if (-not (Test-Path -LiteralPath $Exe -PathType Leaf)) { Write-Host "smoke: no launcher at $Exe"; exit 2 }

$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$client = Join-Path $root 'scripts\ci\smoke-client.mjs'
$homeDir = Join-Path ([System.IO.Path]::GetTempPath()) ("mobideck-smoke-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $homeDir | Out-Null
$stdout = Join-Path $homeDir 'companion.log'
$stderr = Join-Path $homeDir 'companion.err.log'
$cameraPort = (& node $client free-port).Trim()
$webcamPort = (& node $client free-port).Trim()

# Start-Process passes the parent's environment: set the child's values here, restore them after.
$saved = @{}
$childEnv = @{
  MOBIDECK_HOME             = $homeDir
  MOBIDECK_CAMERA_PORT      = $cameraPort
  MOBIDECK_WEBCAM_HTTP_PORT = $webcamPort
  MOBIDECK_PORT             = $null
  JAVA_TOOL_OPTIONS         = $null
}
foreach ($name in $childEnv.Keys) {
  $saved[$name] = [Environment]::GetEnvironmentVariable($name)
  [Environment]::SetEnvironmentVariable($name, $childEnv[$name])
}

Write-Host "smoke: $Exe --headless start --port $Port --no-os (MOBIDECK_HOME=$homeDir, camera ports $cameraPort / $webcamPort)"
try {
  $app = Start-Process -FilePath $Exe -ArgumentList @('--headless', 'start', '--port', "$Port", '--no-os') `
    -RedirectStandardOutput $stdout -RedirectStandardError $stderr -PassThru
} finally {
  foreach ($name in $saved.Keys) { [Environment]::SetEnvironmentVariable($name, $saved[$name]) }
}

$clientArgs = @($client, '--port', "$Port", '--log', $stdout, '--pid', "$($app.Id)", '--timeout-ms', "$TimeoutMs")
if ($RequirePairing) { $clientArgs += '--require-pairing' }

# PowerShell children would mean an OS edge ran despite --no-os. Watched every 0.2 s while the client
# runs (as smoke-unix.sh does), so a short-lived one is seen too, not only one still alive at the end.
$node = New-Object System.Diagnostics.ProcessStartInfo
$node.FileName = (Get-Command node -CommandType Application | Select-Object -First 1).Source
foreach ($arg in $clientArgs) { $node.ArgumentList.Add([string]$arg) }
$node.UseShellExecute = $false
$clientProcess = [System.Diagnostics.Process]::Start($node)
$spawned = @{}
do {
  Get-CimInstance Win32_Process -Filter "ParentProcessId = $($app.Id)" -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -match '^(powershell|pwsh)\.exe$' } |
    ForEach-Object { $spawned["$($_.Name) (pid $($_.ProcessId))"] = $true }
} until ($clientProcess.WaitForExit(200))
$clientProcess.WaitForExit()
$result = if ($clientProcess.ExitCode -eq 0) { 0 } else { 1 }

if ($spawned.Count -gt 0) {
  Write-Host "FAIL: the companion started $($spawned.Keys -join ', ') despite --no-os"
  $result = 1
} else {
  Write-Host 'ok: no PowerShell child process'
}

if ($app.HasExited) {
  Write-Host "FAIL: the companion was not running at the end of the smoke test (exit $($app.ExitCode))"
  $result = 1
} else {
  Stop-Process -Id $app.Id -Force
  if ($app.WaitForExit(15000)) { Write-Host 'ok: the companion stopped' }
  else { Write-Host 'FAIL: the companion did not stop within 15 s'; $result = 1 }
}

if ($result -eq 0) {
  Remove-Item -LiteralPath $homeDir -Recurse -Force -ErrorAction SilentlyContinue
  Write-Host 'smoke: passed'
} else {
  Write-Host "smoke: FAILED; companion output ($homeDir):"
  foreach ($file in @($stdout, $stderr)) {
    if (Test-Path -LiteralPath $file) { Get-Content -LiteralPath $file -Tail 60 | ForEach-Object { "    $_" } }
  }
}
exit $result
