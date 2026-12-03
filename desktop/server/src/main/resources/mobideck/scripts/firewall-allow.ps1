# MobiDeck (phase 7 WIN-PACKAGING): lets phones on this network reach the companion. Runs only after
# the user clicked "Allow phones on this network"; starts ONE elevated netsh.exe (one UAC prompt).
# WindowsFirewall.kt runs it.
# In (environment, never in this text):
#   MOBIDECK_FIREWALL_RULE     the rule's display name, e.g. "MobiDeck Beta (TCP 7711)"
#   MOBIDECK_FIREWALL_PORT     the server's TCP port (used when there is no program)
#   MOBIDECK_FIREWALL_PROGRAM  the packaged launcher's full path (may be empty)
# Out: the last line of stdout: added | declined | failed:<message>
#
# An elevated process does not inherit this one's environment, so the values travel on netsh's
# command line. They are checked here first (a rule name of letters, digits, spaces and ()._-, a
# number, a rooted path without quotes), so quoting them is enough. netsh parses name="…" itself.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
# Java reads stdout as UTF-8 (no console when there is none to set: ignored).
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }
$name = [string]$env:MOBIDECK_FIREWALL_RULE
$port = [string]$env:MOBIDECK_FIREWALL_PORT
$program = [string]$env:MOBIDECK_FIREWALL_PROGRAM

if ($name -notmatch '^[A-Za-z0-9 ()._-]{1,80}$') { 'failed:bad rule name'; exit 2 }
if ($port -notmatch '^[0-9]{1,5}$') { 'failed:bad port'; exit 2 }
if ($program -and ($program.Contains('"') -or -not [System.IO.Path]::IsPathRooted($program))) { 'failed:bad program path'; exit 2 }

function Quoted([string]$value) { '"' + $value + '"' }

# Windows' own prompt, when cancelled, leaves inbound block rules for the program; a block rule beats
# any allow rule, so changing those is the one thing that helps then. Only blocks that cover a private
# or domain network count (firewall-status.ps1 says 'blocked' for nothing else), and the change never
# opens Public: every inbound rule of this program becomes an allow rule for private and domain
# networks only (a Public network is then left to Windows' default, which blocks).
$blocked = $false
if ($program) {
  $blocked = @(Get-NetFirewallApplicationFilter -PolicyStore PersistentStore -Program $program -ErrorAction SilentlyContinue |
    Get-NetFirewallRule -ErrorAction SilentlyContinue |
    Where-Object { [string]$_.Enabled -eq 'True' -and [string]$_.Direction -eq 'Inbound' -and [string]$_.Action -eq 'Block' -and
      ([string]$_.Profile -match 'Any|Private|Domain') }).Count -gt 0
}
if ($blocked) {
  $netsh = @('advfirewall', 'firewall', 'set', 'rule', 'name=all', 'dir=in', ('program=' + (Quoted $program)),
    'new', 'action=allow', 'profile=private,domain')
} elseif ($program) {
  # TCP (the server) and UDP (mDNS answers) of this program only; private and domain networks.
  $netsh = @('advfirewall', 'firewall', 'add', 'rule', ('name=' + (Quoted $name)), 'dir=in', 'action=allow', 'enable=yes',
    'profile=private,domain', ('program=' + (Quoted $program)))
} else {
  $netsh = @('advfirewall', 'firewall', 'add', 'rule', ('name=' + (Quoted $name)), 'dir=in', 'action=allow', 'enable=yes',
    'profile=private,domain', 'protocol=TCP', ('localport=' + $port))
}

# Process.Start with Verb runas (not Start-Process, which drops the Win32Exception): UAC "No" is
# ERROR_CANCELLED (1223) whatever the Windows display language.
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
if ($process.ExitCode -eq 0) { 'added'; exit 0 }
'failed:netsh exited with ' + $process.ExitCode
exit 1
