$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
Add-Type -AssemblyName System.Windows.Forms
$d = [System.Windows.Forms.Clipboard]::GetDataObject()
$r = @{}
$hidden = @('ExcludeClipboardContentFromMonitorProcessing', 'CanIncludeInClipboardHistory', 'Clipboard Viewer Ignore')
if ($d -ne $null) {
  if (@($hidden | Where-Object { $d.GetDataPresent($_) }).Count -gt 0) { $r.concealed = $true }
  elseif ($d.GetDataPresent([System.Windows.Forms.DataFormats]::UnicodeText)) {
    $t = [string]$d.GetData([System.Windows.Forms.DataFormats]::UnicodeText)
    if ($t.Length -gt [int]$env:MD_MAX) { $r.tooLong = $true } else { $r.text = $t }
  }
}
ConvertTo-Json -Compress $r