// v1.4 remote input on Windows: ONE long-lived PowerShell process that compiles a tiny SendInput
// wrapper once and then reads commands (see commands.ts) on stdin. Same line protocol and the same
// dry-run switch (MD_INPUT_DRY_RUN=1: build the INPUT structs, never call SendInput) as macOS.
//
// The script is a constant; phone input only ever arrives as stdin lines of numbers / base64.

import type { SpawnSpec } from './helper-process.ts';

const POWERSHELL = 'powershell.exe';

const SEND_INPUT_CSHARP = `
using System;
using System.Runtime.InteropServices;
public static class MdInput {
  [StructLayout(LayoutKind.Sequential)] struct MOUSEINPUT { public int dx; public int dy; public uint mouseData; public uint dwFlags; public uint time; public IntPtr dwExtraInfo; }
  [StructLayout(LayoutKind.Sequential)] struct KEYBDINPUT { public ushort wVk; public ushort wScan; public uint dwFlags; public uint time; public IntPtr dwExtraInfo; }
  [StructLayout(LayoutKind.Explicit)] struct INPUTUNION { [FieldOffset(0)] public MOUSEINPUT mi; [FieldOffset(0)] public KEYBDINPUT ki; }
  [StructLayout(LayoutKind.Sequential)] struct INPUT { public uint type; public INPUTUNION u; }
  [DllImport("user32.dll", SetLastError = true)] static extern uint SendInput(uint count, INPUT[] inputs, int size);
  public static bool Dry = false;
  static bool Send(INPUT input) {
    if (Dry) return true;
    return SendInput(1, new INPUT[] { input }, Marshal.SizeOf(typeof(INPUT))) == 1;
  }
  public static bool Mouse(int dx, int dy, int data, uint flags) {
    INPUT i = new INPUT(); i.type = 0;
    i.u.mi.dx = dx; i.u.mi.dy = dy; i.u.mi.mouseData = unchecked((uint)data); i.u.mi.dwFlags = flags;
    return Send(i);
  }
  public static bool Key(ushort vk, ushort scan, uint flags) {
    INPUT i = new INPUT(); i.type = 1;
    i.u.ki.wVk = vk; i.u.ki.wScan = scan; i.u.ki.dwFlags = flags;
    return Send(i);
  }
}`;

// MOUSEEVENTF_MOVE 0x1, LEFTDOWN 0x2, LEFTUP 0x4, RIGHTDOWN 0x8, RIGHTUP 0x10, MIDDLEDOWN 0x20,
// MIDDLEUP 0x40, WHEEL 0x800, HWHEEL 0x1000. KEYEVENTF_KEYUP 0x2, KEYEVENTF_UNICODE 0x4.
// Wheel: positive = away from the user (scroll up), so dy > 0 ("towards the end") is negated.
// 120 units = one notch ≈ 100 px of content, hence the 1.2 factor.
export const WINDOWS_INPUT_HELPER_PS = `$ErrorActionPreference = 'Stop'
Add-Type -TypeDefinition @'
${SEND_INPUT_CSHARP}
'@
[MdInput]::Dry = ($env:MD_INPUT_DRY_RUN -eq '1')
$buttons = @{ l = @(0x2, 0x4); r = @(0x8, 0x10); m = @(0x20, 0x40) }
$held = @{}
function Num([string]$s) { $n = [int]$s; if ($n -lt -100000 -or $n -gt 100000) { throw 'bad number' }; return $n }
function TypeText([string]$text) {
  foreach ($ch in $text.Replace("\`r\`n", "\`n").ToCharArray()) {
    if ($ch -eq "\`n") { $ok = [MdInput]::Key(0x0D, 0, 0) -and [MdInput]::Key(0x0D, 0, 2) }
    elseif ($ch -eq "\`t") { $ok = [MdInput]::Key(0x09, 0, 0) -and [MdInput]::Key(0x09, 0, 2) }
    else { $ok = [MdInput]::Key(0, [uint16]$ch, 4) -and [MdInput]::Key(0, [uint16]$ch, 6) }
    if (-not $ok) { return $false }
  }
  return $true
}
function Handle([string]$line) {
  $p = $line.Split(' ')
  switch ($p[0]) {
    'p' { if ([MdInput]::Dry) { return 'ok dry' } else { return 'ok' } }
    'm' { $ok = [MdInput]::Mouse((Num $p[1]), (Num $p[2]), 0, 0x1); $what = "move $($p[1]) $($p[2])" }
    's' {
      $ok = $true
      $dy = Num $p[2]; $dx = Num $p[1]
      if ($dy -ne 0) { $ok = [MdInput]::Mouse(0, 0, [int](-$dy * 1.2), 0x800) }
      if ($ok -and $dx -ne 0) { $ok = [MdInput]::Mouse(0, 0, [int]($dx * 1.2), 0x1000) }
      $what = "scroll $dx $dy"
    }
    'b' {
      $spec = $buttons[$p[1]]; if (-not $spec) { return 'err bad button' }
      $down = $p[2] -eq 'd'
      $ok = [MdInput]::Mouse(0, 0, 0, $(if ($down) { $spec[0] } else { $spec[1] }))
      $held[$p[1]] = $down
      $what = "button $($p[1]) $($p[2])"
    }
    'k' {
      $vk = [uint16](Num $p[1])
      $mods = @(); if ($p[2] -ne '-') { $mods = $p[2].Split(',') | ForEach-Object { [uint16](Num $_) } }
      $ok = $true
      foreach ($m in $mods) { $ok = $ok -and [MdInput]::Key($m, 0, 0) }
      $ok = $ok -and [MdInput]::Key($vk, 0, 0) -and [MdInput]::Key($vk, 0, 2)
      [array]::Reverse($mods)
      foreach ($m in $mods) { $ok = [MdInput]::Key($m, 0, 2) -and $ok }
      $what = "key $vk mods $($p[2])"
    }
    't' {
      $text = [System.Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($p[1]))
      $ok = TypeText $text
      $what = "text $($text.Length)"
    }
    default { return 'err unknown command' }
  }
  if (-not $ok) { return 'err Windows blocked the input (is an elevated window in front?)' }
  if ([MdInput]::Dry) { return "ok dry $what" }
  return 'ok'
}
while ($null -ne ($line = [Console]::In.ReadLine())) {
  try { $reply = Handle $line } catch { $reply = 'err ' + ($_.Exception.Message -replace '[\\r\\n]+', ' ') }
  [Console]::Out.WriteLine($reply)
  [Console]::Out.Flush()
}
foreach ($b in @($held.Keys)) { if ($held[$b]) { [void][MdInput]::Mouse(0, 0, 0, $buttons[$b][1]) } }`;

export function windowsInputHelperSpawn(options: { dryRun?: boolean } = {}): SpawnSpec {
  return {
    file: POWERSHELL,
    args: ['-NoProfile', '-NonInteractive', '-Command', WINDOWS_INPUT_HELPER_PS],
    env: options.dryRun ? { MD_INPUT_DRY_RUN: '1' } : {},
  };
}
