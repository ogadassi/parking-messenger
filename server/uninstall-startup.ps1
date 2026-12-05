# Stops the Parking Messenger server and removes it from Windows startup.
Unregister-ScheduledTask -TaskName 'Parking Messenger Server' -Confirm:$false -ErrorAction SilentlyContinue
Remove-ItemProperty -Path 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run' -Name 'ParkingMessengerServer' -ErrorAction SilentlyContinue
$dir = Split-Path -Parent $MyInvocation.MyCommand.Path
Get-CimInstance Win32_Process -Filter "Name = 'node.exe'" | Where-Object { $_.CommandLine -like "*$dir*server.js*" } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }
Get-CimInstance Win32_Process -Filter "Name = 'ngrok.exe'" | Where-Object { $_.CommandLine -like "*$dir*ngrok.yml*" } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }
Write-Host 'Parking Messenger server stopped and removed from startup.'
