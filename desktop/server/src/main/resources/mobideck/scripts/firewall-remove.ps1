# MobiDeck (phase 7 review): takes back what "Allow phones on this network" changed. Runs only after
# the user clicked "Remove rule" in Settings (also the step before uninstalling: an MSI cannot remove
# a rule it did not add); starts ONE elevated netsh.exe (one UAC prompt). WindowsFirewall.kt runs it.
# In (environment, never in this text):
#   MOBIDECK_FIREWALL_RULE     the rule's display name, e.g. "MobiDeck Beta (TCP 7711)"
#   MOBIDECK_FIREWALL_PROGRAM  the packaged launcher's full path (may be empty)
# Out: the last line of stdout: removed | declined | failed:<message>
#
# With a program: every inbound rule for that program (the app's own rule, rules Windows' own prompt
# added, and block rules that "Allow" turned into allow rules). Without one: the named rule only.
# The values are checked as in firewall-allow.ps1 before they reach netsh's command line.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
# Java reads stdout as UTF-8 (no console when there is none to set: ignored).
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }
$name = [string]$env:MOBIDECK_FIREWALL_RULE
$program = [string]$env:MOBIDECK_FIREWALL_PROGRAM

if ($name -notmatch '^[A-Za-z0-9 ()._-]{1,80}$') { 'failed:bad rule name'; exit 2 }
if ($program -and ($program.Contains('"') -or -not [System.IO.Path]::IsPathRooted($program))) { 'failed:bad program path'; exit 2 }

function Quoted([string]$value) { '"' + $value + '"' }

if ($program) {
  $netsh = @('advfirewall', 'firewall', 'delete', 'rule', 'name=all', 'dir=in', ('program=' + (Quoted $program)))
} else {
  $netsh = @('advfirewall', 'firewall', 'delete', 'rule', ('name=' + (Quoted $name)), 'dir=in')
}

# Process.Start with Verb runas: UAC "No" is ERROR_CANCELLED (1223) whatever the display language.
$start = New-Object System.Diagnostics.ProcessStartInfo
$start.FileName = Join-Path $env:SystemRoot 'System32\netsh.exe'
$start.Arguments = $netsh -join ' '
$start.Verb = 'runas'
$start.UseShellExecute = $true
$start.WindowStyle = [System.Diagnostics.ProcessWindowStyle]::Hidden
try {
  $process = [System.Diagnostics.Process]::Start($start)
} catch {
  $win32 = $_.Exception
  while ($win32 -and -not ($win32 -is [System.ComponentModel.Win32Exception])) { $win32 = $win32.InnerException }
  if ($win32 -and $win32.NativeErrorCode -eq 1223) { 'declined'; exit 0 }
  if ($win32) { 'failed:' + $win32.Message } else { 'failed:' + $_.Exception.Message }
  exit 1
}
$process.WaitForExit()
# netsh exits 1 with "No rules match" when there was nothing to delete; WindowsFirewall re-checks.
if ($process.ExitCode -eq 0) { 'removed'; exit 0 }
'failed:netsh exited with ' + $process.ExitCode
exit 1
