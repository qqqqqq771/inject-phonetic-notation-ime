# Installs the KMP 拼音 input method for all users (needs administrator rights; asks for UAC).
# Copies the files next to this script to "Program Files\KmpPinyin", registers the DLL and adds
# a Start-menu shortcut to the settings app (KMP 拼音 设置).
$ErrorActionPreference = 'Stop'
$src = $PSScriptRoot
$principal = New-Object Security.Principal.WindowsPrincipal ([Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    $p = Start-Process powershell.exe -Verb RunAs -Wait -PassThru `
        -ArgumentList "-NoProfile -ExecutionPolicy Bypass -File `"$PSCommandPath`""
    exit $p.ExitCode
}

$dir = Join-Path $env:ProgramFiles 'KmpPinyin'
New-Item -ItemType Directory -Force $dir | Out-Null
# Apps that still have the previous DLL loaded keep it locked: move it aside (allowed while loaded).
Get-ChildItem $dir -Filter '*.old*' -ErrorAction SilentlyContinue | ForEach-Object { try { Remove-Item $_.FullName -Force } catch {} }
$dll = Join-Path $dir 'KmpPinyinIme.dll'
if (Test-Path $dll) {
    try { Remove-Item $dll -Force } catch { Rename-Item $dll ("KmpPinyinIme.dll.old" + (Get-Date -Format 'yyyyMMddHHmmss')) }
}
# The settings app may be open: close it so it can be replaced.
Get-Process KmpPinyinSettings -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
foreach ($f in 'KmpPinyinIme.dll', 'KmpPinyinSettings.exe', 'pinyin_dict.txt', 'ja_dict.txt', 'KmpPinyin.ico') {
    Copy-Item (Join-Path $src $f) $dir -Force
}
$r = Start-Process regsvr32.exe -ArgumentList "/s `"$dll`"" -Wait -PassThru
if ($r.ExitCode -ne 0) {
    Write-Host "regsvr32 failed ($($r.ExitCode)); see $env:TEMP\KmpPinyinIme.log" -ForegroundColor Red
    exit 1
}
$lnk = Join-Path $env:ProgramData 'Microsoft\Windows\Start Menu\Programs\KMP 拼音 设置.lnk'
$shell = New-Object -ComObject WScript.Shell
$s = $shell.CreateShortcut($lnk)
$s.TargetPath = Join-Path $dir 'KmpPinyinSettings.exe'
$s.WorkingDirectory = $dir
$s.IconLocation = (Join-Path $dir 'KmpPinyin.ico') + ',0'
$s.Description = 'KMP 拼音输入法设置（键位设置）'
$s.Save()
Write-Host "Installed to $dir" -ForegroundColor Green
Write-Host 'Settings: Start menu > KMP 拼音 设置.'
Write-Host 'Switch to it with Win+Space. If it is not listed: Settings > Time & language > Language & region >'
Write-Host '中文(简体) > Language options > Keyboards > Add a keyboard > KMP 拼音输入法.'
exit 0
