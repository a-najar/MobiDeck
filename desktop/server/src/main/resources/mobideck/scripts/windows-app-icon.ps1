$ErrorActionPreference = 'Stop'; Add-Type -AssemblyName System.Drawing;
$p = $env:MD_APP;
if (-not ([System.IO.Path]::IsPathRooted($p) -and (Test-Path -LiteralPath $p -PathType Leaf))) {
  $exe = if ($p.ToLower().EndsWith('.exe')) { $p } else { $p + '.exe' };
  $found = $null;
  foreach ($root in @('HKCU:', 'HKLM:')) {
    $key = Join-Path ($root + '\SOFTWARE\Microsoft\Windows\CurrentVersion\App Paths') $exe;
    if (-not $found -and (Test-Path -LiteralPath $key)) { $found = (Get-Item -LiteralPath $key).GetValue('') }
  }
  if (-not $found) { $found = (Get-Command -Name $p -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source }
  $p = $found.Trim('"');
}
$src = ([System.Drawing.Icon]::ExtractAssociatedIcon($p)).ToBitmap();

try {
  $scale = [Math]::Min(1.0, [Math]::Min(256.0 / $src.Width, 256.0 / $src.Height));
  $w = [Math]::Max(1, [int][Math]::Round($src.Width * $scale));
  $h = [Math]::Max(1, [int][Math]::Round($src.Height * $scale));
  $bmp = New-Object System.Drawing.Bitmap $w, $h;
  $g = [System.Drawing.Graphics]::FromImage($bmp);
  $g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic;
  $g.DrawImage($src, 0, 0, $w, $h);
  $g.Dispose();
  $bmp.Save($env:MD_OUT, [System.Drawing.Imaging.ImageFormat]::Png);
  $bmp.Dispose();
} finally { $src.Dispose() }