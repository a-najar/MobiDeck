$ErrorActionPreference = 'SilentlyContinue';
Add-Type @'
using System; using System.Runtime.InteropServices;
public static class MdFg {
  [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
  [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
}
'@;
$last = '';
while (-not (-not (Get-Process -Id ([int]$env:MD_PARENT_PID) -ErrorAction SilentlyContinue))) {
  $line = '';
  $h = [MdFg]::GetForegroundWindow();
  if ($h -ne [IntPtr]::Zero) {
    $fgPid = 0; [void][MdFg]::GetWindowThreadProcessId($h, [ref]$fgPid);
    $p = Get-Process -Id $fgPid;
    if ($p) {
      $desc = $p.Description; if (-not $desc) { $desc = $p.ProcessName }
      $line = (@{ name = $desc; exe = $p.ProcessName; path = $p.Path; pid = $p.Id } | ConvertTo-Json -Compress);
    }
  }
  if ($line -and $line -ne $last) { $last = $line; [Console]::Out.WriteLine($line); [Console]::Out.Flush() }
  Start-Sleep -Milliseconds 700;
}