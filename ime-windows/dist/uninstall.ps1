# Unregisters the KMP 拼音 input method and removes its files (needs administrator rights).
$principal = New-Object Security.Principal.WindowsPrincipal ([Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    $p = Start-Process powershell.exe -Verb RunAs -Wait -PassThru `
        -ArgumentList "-NoProfile -ExecutionPolicy Bypass -File `"$PSCommandPath`""
    exit $p.ExitCode
}
$dir = Join-Path $env:ProgramFiles 'KmpPinyin'
$dll = Join-Path $dir 'KmpPinyinIme.dll'
if (Test-Path $dll) {
    $r = Start-Process regsvr32.exe -ArgumentList "/u /s `"$dll`"" -Wait -PassThru
    if ($r.ExitCode -ne 0) { Write-Host "regsvr32 /u failed ($($r.ExitCode))" -ForegroundColor Yellow }
}
Get-Process KmpPinyinSettings -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
Remove-Item (Join-Path $env:ProgramData 'Microsoft\Windows\Start Menu\Programs\KMP 拼音 设置.lnk') -Force -ErrorAction SilentlyContinue
# Files still loaded by running apps cannot be deleted until those apps exit (or after a sign-out).
Remove-Item $dir -Recurse -Force -ErrorAction SilentlyContinue
if (Test-Path $dir) { Write-Host "Some files in $dir are in use; delete the folder after restarting." -ForegroundColor Yellow }
else { Write-Host 'Uninstalled.' -ForegroundColor Green }
Write-Host "Learned words and key settings are kept in $env:APPDATA\KmpPinyin (delete it to forget them)."
exit 0
