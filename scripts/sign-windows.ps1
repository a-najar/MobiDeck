<#
Authenticode-signs MobiDeck's Windows files (the launcher .exe, the .msi) with signtool (phase 7, WIN-PACKAGING).

  powershell -NoProfile -ExecutionPolicy Bypass -File scripts\sign-windows.ps1 -Path <file> [-Path <file> ...] [-Plan]

The certificate comes from the environment only, never from the command line:
  WINDOWS_CERT_PFX_BASE64 + WINDOWS_CERT_PASSWORD   a code-signing .pfx (Base64) and its password: imported
                                                     into the current user's store for the run (the password
                                                     never reaches a command line or a log), removed after.
  WINDOWS_CERT_SHA1                                  or: the thumbprint of a code-signing certificate already
                                                     in the current user's store (e.g. on a hardware token).
  WINDOWS_TIMESTAMP_URL                              RFC 3161 server (default http://timestamp.digicert.com).
  SIGNTOOL                                           signtool.exe (default: the newest Windows 10/11 SDK one).

Runs: signtool sign /fd SHA256 /tr <url> /td SHA256 /sha1 <thumbprint> /s My /d <name> <file>, then
signtool verify /pa <file>. -Plan prints what it would do and signs nothing. Exits non-zero on failure.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string[]]$Path,
    [string]$Description = 'MobiDeck',
    [switch]$Plan
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

function Fail([string]$message, [int]$code = 1) {
    [Console]::Error.WriteLine("sign-windows: $message")
    exit $code
}

$timestamp = if ($env:WINDOWS_TIMESTAMP_URL) { $env:WINDOWS_TIMESTAMP_URL } else { 'http://timestamp.digicert.com' }
$source = if ($env:WINDOWS_CERT_PFX_BASE64) { 'pfx' } elseif ($env:WINDOWS_CERT_SHA1) { 'store' } else { $null }
if (-not $source) { Fail 'no certificate: set WINDOWS_CERT_PFX_BASE64 + WINDOWS_CERT_PASSWORD, or WINDOWS_CERT_SHA1' 2 }
if ($source -eq 'pfx' -and -not $env:WINDOWS_CERT_PASSWORD) { Fail 'WINDOWS_CERT_PFX_BASE64 needs WINDOWS_CERT_PASSWORD' 2 }
foreach ($file in $Path) {
    if (-not (Test-Path -LiteralPath $file -PathType Leaf)) { Fail "no such file: $file" 2 }
}

function Find-SignTool {
    if ($env:SIGNTOOL) { return $env:SIGNTOOL }
    $kits = Join-Path ${env:ProgramFiles(x86)} 'Windows Kits\10\bin'
    $found = Get-ChildItem -Path $kits -Filter signtool.exe -Recurse -ErrorAction SilentlyContinue |
        Where-Object { $_.FullName -match '\\x64\\' } |
        Sort-Object { $_.Directory.Parent.Name } -Descending |
        Select-Object -First 1
    if (-not $found) { Fail 'signtool.exe not found (install the Windows SDK or set SIGNTOOL)' }
    return $found.FullName
}

Write-Output "certificate: $(if ($source -eq 'pfx') { 'WINDOWS_CERT_PFX_BASE64 (imported for this run)' } else { 'WINDOWS_CERT_SHA1 (current user store)' })"
Write-Output "timestamp:   $timestamp"
foreach ($file in $Path) { Write-Output "sign:        $file" }
if ($Plan) { exit 0 }

$signtool = Find-SignTool
$imported = $null
try {
    if ($source -eq 'pfx') {
        $pfx = Join-Path ([System.IO.Path]::GetTempPath()) ("mobideck-sign-" + [guid]::NewGuid().ToString('N') + '.pfx')
        try {
            [System.IO.File]::WriteAllBytes($pfx, [Convert]::FromBase64String($env:WINDOWS_CERT_PFX_BASE64))
            $password = ConvertTo-SecureString -String $env:WINDOWS_CERT_PASSWORD -AsPlainText -Force
            $imported = Import-PfxCertificate -FilePath $pfx -CertStoreLocation Cert:\CurrentUser\My -Password $password
        } finally {
            Remove-Item -LiteralPath $pfx -Force -ErrorAction SilentlyContinue
        }
        $thumbprint = @($imported)[0].Thumbprint
    } else {
        $thumbprint = $env:WINDOWS_CERT_SHA1 -replace '\s', ''
    }

    foreach ($file in $Path) {
        & $signtool sign /fd SHA256 /tr $timestamp /td SHA256 /sha1 $thumbprint /s My /d $Description $file
        if ($LASTEXITCODE -ne 0) { Fail "signtool sign failed for $file ($LASTEXITCODE)" }
        & $signtool verify /pa $file
        if ($LASTEXITCODE -ne 0) { Fail "signtool verify failed for $file ($LASTEXITCODE)" }
    }
} finally {
    if ($imported) {
        foreach ($certificate in @($imported)) {
            Remove-Item -LiteralPath "Cert:\CurrentUser\My\$($certificate.Thumbprint)" -Force -ErrorAction SilentlyContinue
        }
    }
}
Write-Output "signed $($Path.Count) file(s)"
exit 0
