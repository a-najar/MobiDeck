# MobiDeck (phase 7 WIN-PACKAGING): can phones on this network reach the companion through Windows
# Defender Firewall? Read-only: never elevates, never changes a rule. Not a port of a TypeScript
# script (the Electron app relied on Windows' own prompt); WindowsFirewall.kt runs it.
# In (environment, never in this text):
#   MOBIDECK_FIREWALL_RULE     the rule's display name, e.g. "MobiDeck Beta (TCP 7711)"
#   MOBIDECK_FIREWALL_PROGRAM  the packaged launcher's full path (may be empty)
# Out: one word on the last line of stdout: off | allowed | missing | blocked | public
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$name = [string]$env:MOBIDECK_FIREWALL_RULE
$program = [string]$env:MOBIDECK_FIREWALL_PROGRAM

$on = @(Get-NetFirewallProfile -PolicyStore ActiveStore | Where-Object { [string]$_.Enabled -eq 'True' })
if ($on.Count -eq 0) { 'off'; exit 0 }

function Test-Inbound($rule, [string]$action) {
  [string]$rule.Enabled -eq 'True' -and [string]$rule.Direction -eq 'Inbound' -and [string]$rule.Action -eq $action
}

$programRules = @()
if ($program) {
  $programRules = @(Get-NetFirewallApplicationFilter -PolicyStore ActiveStore -Program $program -ErrorAction SilentlyContinue |
    Get-NetFirewallRule -ErrorAction SilentlyContinue)
}
# A block rule wins over any allow rule (Windows adds one when its own prompt is cancelled).
if (@($programRules | Where-Object { Test-Inbound $_ 'Block' }).Count -gt 0) { 'blocked'; exit 0 }

$named = @(Get-NetFirewallRule -PolicyStore ActiveStore -DisplayName $name -ErrorAction SilentlyContinue)
$allows = @(@($named) + @($programRules) | Where-Object { $_ -ne $null -and (Test-Inbound $_ 'Allow') })
if ($allows.Count -eq 0) { 'missing'; exit 0 }

# The rule must cover the profile of every connected network (Public, Private, DomainAuthenticated).
$profileOf = @{ 'Public' = 'Public'; 'Private' = 'Private'; 'DomainAuthenticated' = 'Domain' }
foreach ($connection in @(Get-NetConnectionProfile -ErrorAction SilentlyContinue)) {
  $wanted = $profileOf[[string]$connection.NetworkCategory]
  if (-not $wanted) { continue }
  $covered = @($allows | Where-Object { $p = [string]$_.Profile; $p -eq 'Any' -or $p -match $wanted }).Count -gt 0
  if (-not $covered) {
    if ($wanted -eq 'Public') { 'public' } else { 'missing' }
    exit 0
  }
}
'allowed'
