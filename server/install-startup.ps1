# Makes the Parking Messenger server start hidden at Windows login (current user), then starts it now.
$dir = Split-Path -Parent $MyInvocation.MyCommand.Path
$vbs = Join-Path $dir 'start-hidden.vbs'
Set-ItemProperty -Path 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run' -Name 'ParkingMessengerServer' -Value "wscript.exe `"$vbs`""
Start-Process wscript.exe -ArgumentList "`"$vbs`""
Write-Host 'Parking Messenger server will start with Windows, and is starting now.'
