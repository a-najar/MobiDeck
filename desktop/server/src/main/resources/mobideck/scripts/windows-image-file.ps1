$ErrorActionPreference = 'Stop'; Add-Type -AssemblyName System.Drawing;
$src = [System.Drawing.Image]::FromFile($env:MD_IN);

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