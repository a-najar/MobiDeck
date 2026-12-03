<#
Builds the MobiDeck desktop companion (Kotlin / Compose Desktop) as a Windows MSI (phase 7, WIN-PACKAGING).

  powershell -NoProfile -ExecutionPolicy Bypass -File scripts\package-windows.ps1 -Channel beta -Version 1.2.3 [-Jdk <JDK home>] [-AllowStable] [-Plan]

  -Channel beta|stable  beta = "MobiDeck Beta", port 7711, next to the Electron app. stable = "MobiDeck",
                        port 7710, the Electron app's name: refused unless -AllowStable (the switch-over,
                        docs/switch-over.md).
  -Version X.Y.Z        X > 0 (jpackage); MSI ProductVersion limits: X, Y < 256, Z < 65536. Default 1.0.0.
  -Jdk <home>           the JDK whose jpackage / jlink build the app (default: MOBIDECK_JDK, else the JDK
                        Gradle runs on). jpackage needs WiX 3 (candle.exe, light.exe) on PATH or in WIX.
  -Plan                 prints the steps with the resolved settings and runs nothing.

Steps:
  1. gradlew :desktopApp:createDistributable   -> desktopApp\build\packaging\main\app\<Name>\<Name>.exe
  2. sign the launcher (scripts\sign-windows.ps1)  only when a certificate is configured (see that script)
  3. gradlew :desktopApp:packageMsi -x createDistributable  (the MSI is built from that app image)
                                                -> desktopApp\build\packaging\main\msi\<Name>-<Version>.msi
  4. sign the MSI                                  only when a certificate is configured
Writes nothing outside desktopApp\build. Never installs, runs or elevates anything. Exits non-zero on failure.
#>
[CmdletBinding()]
param(
    [ValidateSet('beta', 'stable')]
    [string]$Channel = 'beta',
    [string]$Version = '1.0.0',
    [string]$Jdk = $env:MOBIDECK_JDK,
    [switch]$AllowStable,
    [switch]$Plan
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

function Fail([string]$message, [int]$code = 1) {
    [Console]::Error.WriteLine("package-windows: $message")
    exit $code
}

if ($Channel -eq 'stable' -and -not $AllowStable) {
    Fail 'the stable channel takes the Electron app''s name and port 7710; pass -AllowStable for the switch-over (docs/switch-over.md)' 2
}
if ($Version -notmatch '^([1-9][0-9]*)\.([0-9]+)\.([0-9]+)$') {
    Fail "-Version must be X.Y.Z with X > 0 (jpackage), was `"$Version`"" 2
}
if ([int]$Matches[1] -gt 255 -or [int]$Matches[2] -gt 255 -or [int]$Matches[3] -gt 65535) {
    Fail "-Version $Version is over the MSI limits (255.255.65535)" 2
}

$Root = Split-Path -Parent $PSScriptRoot
$AppName = if ($Channel -eq 'stable') { 'MobiDeck' } else { 'MobiDeck Beta' }
$Build = Join-Path $Root 'desktopApp\build'
$AppImage = Join-Path $Build "packaging\main\app\$AppName"
$Launcher = Join-Path $AppImage "$AppName.exe"
$Msi = Join-Path $Build "packaging\main\msi\$AppName-$Version.msi"
$Gradle = Join-Path $Root 'gradlew.bat'
$Signer = Join-Path $PSScriptRoot 'sign-windows.ps1'
$Signing = [bool]($env:WINDOWS_CERT_PFX_BASE64 -or $env:WINDOWS_CERT_SHA1)

$Properties = @("-Pmobideck.channel=$Channel", "-Pmobideck.version=$Version")
if ($Jdk) { $Properties += "-Pmobideck.jdk=$Jdk" }
$Step1 = @(':desktopApp:createDistributable') + $Properties
$Step3 = @(':desktopApp:packageMsi', '-x', ':desktopApp:createDistributable') + $Properties

Write-Output "channel:   $Channel ($AppName)"
Write-Output "version:   $Version"
Write-Output "jdk:       $(if ($Jdk) { $Jdk } else { 'the JDK Gradle runs on' })"
Write-Output "signing:   $(if ($Signing) { 'yes (certificate from the environment)' } else { 'no (unsigned: SmartScreen warns on other PCs)' })"
Write-Output "1. gradle: gradlew.bat $($Step1 -join ' ')"
# Built first: Windows PowerShell 5.1 cannot parse a "..." string with `" escapes nested in $(...).
$SignLauncherStep = if ($Signing) { 'scripts\sign-windows.ps1 "' + $Launcher + '"' } else { 'skip (no certificate)' }
$SignMsiStep = if ($Signing) { 'scripts\sign-windows.ps1 "' + $Msi + '"' } else { 'skip (no certificate)' }
Write-Output "2. sign launcher: $SignLauncherStep"
Write-Output "3. gradle: gradlew.bat $($Step3 -join ' ')"
Write-Output "4. sign msi: $SignMsiStep"
Write-Output "app image: $Launcher"
Write-Output "msi:       $Msi"
if ($Plan) { exit 0 }

function Invoke-Gradle([string[]]$arguments) {
    & $Gradle @arguments
    if ($LASTEXITCODE -ne 0) { Fail "gradlew.bat $($arguments -join ' ') failed ($LASTEXITCODE)" }
}

function Invoke-Signer([string]$file) {
    & powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -File $Signer -Path $file
    if ($LASTEXITCODE -ne 0) { Fail "signing $file failed ($LASTEXITCODE)" }
}

Push-Location $Root
try {
    Invoke-Gradle $Step1
    if (-not (Test-Path -LiteralPath $Launcher -PathType Leaf)) { Fail "no launcher at $Launcher after createDistributable" }
    if ($Signing) { Invoke-Signer $Launcher }

    Invoke-Gradle $Step3
    if (-not (Test-Path -LiteralPath $Msi -PathType Leaf)) { Fail "no MSI at $Msi after packageMsi" }
    if ($Signing) { Invoke-Signer $Msi }
} finally {
    Pop-Location
}

$size = [math]::Round((Get-Item -LiteralPath $Msi).Length / 1MB, 1)
Write-Output "built $Msi ($size MB)"
exit 0
