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
$name = [string]$env:MOBIDECK_FIREWALL_RULE
$port = [string]$env:MOBIDECK_FIREWALL_PORT
$program = [string]$env:MOBIDECK_FIREWALL_PROGRAM

if ($name -notmatch '^[A-Za-z0-9 ()._-]{1,80}$') { 'failed:bad rule name'; exit 2 }
if ($port -notmatch '^[0-9]{1,5}$') { 'failed:bad port'; exit 2 }
if ($program -and ($program.Contains('"') -or -not [System.IO.Path]::IsPathRooted($program))) { 'failed:bad program path'; exit 2 }

function Quoted([string]$value) { '"' + $value + '"' }

# Windows' own prompt, when cancelled, leaves inbound block rules for the program; turning those into
# allow rules is the one change that helps then (a block rule beats any allow rule).
$blocked = $false
if ($program) {
  $blocked = @(Get-NetFirewallApplicationFilter -PolicyStore PersistentStore -Program $program -ErrorAction SilentlyContinue |
    Get-NetFirewallRule -ErrorAction SilentlyContinue |
    Where-Object { [string]$_.Enabled -eq 'True' -and [string]$_.Direction -eq 'Inbound' -and [string]$_.Action -eq 'Block' }).Count -gt 0
}
if ($blocked) {
  $netsh = @('advfirewall', 'firewall', 'set', 'rule', 'name=all', 'dir=in', ('program=' + (Quoted $program)), 'new', 'action=allow')
} elseif ($program) {
  # TCP (the server) and UDP (mDNS answers) of this program only; private and domain networks.
  $netsh = @('advfirewall', 'firewall', 'add', 'rule', ('name=' + (Quoted $name)), 'dir=in', 'action=allow', 'enable=yes',
    'profile=private,domain', ('program=' + (Quoted $program)))
} else {
  $netsh = @('advfirewall', 'firewall', 'add', 'rule', ('name=' + (Quoted $name)), 'dir=in', 'action=allow', 'enable=yes',
    'profile=private,domain', 'protocol=TCP', ('localport=' + $port))
}

try {
  $process = Start-Process -FilePath (Join-Path $env:SystemRoot 'System32\netsh.exe') -ArgumentList ($netsh -join ' ') `
    -Verb RunAs -WindowStyle Hidden -Wait -PassThru
} catch {
  $code = 0
  $inner = $_.Exception.InnerException
  if ($inner -is [System.ComponentModel.Win32Exception]) { $code = $inner.NativeErrorCode }
  # ERROR_CANCELLED: the user answered No to the UAC prompt.
  if ($code -eq 1223 -or $_.Exception.Message -match 'canceled by the user') { 'declined'; exit 0 }
  'failed:' + $_.Exception.Message
  exit 1
}
if ($process.ExitCode -eq 0) { 'added'; exit 0 }
'failed:netsh exited with ' + $process.ExitCode
exit 1
