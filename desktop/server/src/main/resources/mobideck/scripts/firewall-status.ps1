# MobiDeck (phase 7 WIN-PACKAGING): can phones on this network reach the companion through Windows
# Defender Firewall? Read-only: never elevates, never changes a rule. Not a port of a TypeScript
# script (the Electron app relied on Windows' own prompt); WindowsFirewall.kt runs it.
# In (environment, never in this text):
#   MOBIDECK_FIREWALL_RULE     the rule's display name, e.g. "MobiDeck Beta (TCP 7711)"
#   MOBIDECK_FIREWALL_PROGRAM  the packaged launcher's full path (may be empty)
# Out: one word on the last line of stdout: off | allowed | missing | blocked | public
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
# Java reads stdout as UTF-8 (no console when there is none to set: ignored).
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }
$name = [string]$env:MOBIDECK_FIREWALL_RULE
$program = [string]$env:MOBIDECK_FIREWALL_PROGRAM

$on = @(Get-NetFirewallProfile -PolicyStore ActiveStore | Where-Object { [string]$_.Enabled -eq 'True' })
if ($on.Count -eq 0) { 'off'; exit 0 }

function Test-Inbound($rule, [string]$action) {
  [string]$rule.Enabled -eq 'True' -and [string]$rule.Direction -eq 'Inbound' -and [string]$rule.Action -eq $action
}
function Test-Covers($rule, [string]$wanted) { $p = [string]$rule.Profile; $p -eq 'Any' -or $p -match $wanted }

# The profile of every connected network (Public, Private, DomainAuthenticated).
$profileOf = @{ 'Public' = 'Public'; 'Private' = 'Private'; 'DomainAuthenticated' = 'Domain' }
$connected = @(@(Get-NetConnectionProfile -ErrorAction SilentlyContinue) | ForEach-Object { $profileOf[[string]$_.NetworkCategory] } | Where-Object { $_ })
$publicOnly = $connected.Count -gt 0 -and @($connected | Where-Object { $_ -ne 'Public' }).Count -eq 0

$programRules = @()
if ($program) {
  $programRules = @(Get-NetFirewallApplicationFilter -PolicyStore ActiveStore -Program $program -ErrorAction SilentlyContinue |
    Get-NetFirewallRule -ErrorAction SilentlyContinue)
}
# A block rule wins over any allow rule, but only on the profiles it covers. Windows' own prompt adds
# one for Public when only Private was ticked (or when it was cancelled on a Public network); that one
# must not count on a Private network. Only a block on a connected private/domain network is 'blocked'
# (no network known: any private/domain block).
$privateProfiles = @($connected | Where-Object { $_ -ne 'Public' })
if ($connected.Count -eq 0) { $privateProfiles = @('Private', 'Domain') }
$blocks = @($programRules | Where-Object { Test-Inbound $_ 'Block' })
foreach ($wanted in $privateProfiles) {
  if (@($blocks | Where-Object { Test-Covers $_ $wanted }).Count -gt 0) { 'blocked'; exit 0 }
}

$named = @(Get-NetFirewallRule -PolicyStore ActiveStore -DisplayName $name -ErrorAction SilentlyContinue)
$allows = @(@($named) + @($programRules) | Where-Object { $_ -ne $null -and (Test-Inbound $_ 'Allow') })
# Only Public networks: the app's rule never covers them, so there is nothing to elevate for.
if ($allows.Count -eq 0) { if ($publicOnly) { 'public' } else { 'missing' }; exit 0 }

# The rule must cover the profile of every connected network.
foreach ($wanted in $connected) {
  $covered = @($allows | Where-Object { Test-Covers $_ $wanted }).Count -gt 0
  if (-not $covered) {
    if ($wanted -eq 'Public') { 'public' } else { 'missing' }
    exit 0
  }
}
'allowed'
