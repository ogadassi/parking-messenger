# Keeps the Parking Messenger server running (hidden) whenever you're logged in to Windows, and starts it now.
# Run it from an ADMIN PowerShell: Windows only lets admins create scheduled tasks.
# Uses a scheduled task instead of a "Run" entry, because Windows sometimes skips Run entries at login.
# The task starts the server at login, and also fires every 3 minutes: while the server runs, Windows skips
# that start (the task is still running), so it only brings the server back if it crashed or never started.
$isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if (-not $isAdmin) {
    Write-Host 'Run this from an admin PowerShell (right-click PowerShell > Run as administrator). Nothing was changed.'
    exit 1
}
$dir = Split-Path -Parent $MyInvocation.MyCommand.Path
$vbs = Join-Path $dir 'start-hidden.vbs'
$taskName = 'Parking Messenger Server'
$user = "$env:USERDOMAIN\$env:USERNAME"

$action = New-ScheduledTaskAction -Execute 'wscript.exe' -Argument "`"$vbs`"" -WorkingDirectory $dir
$triggers = @(
    New-ScheduledTaskTrigger -AtLogOn -User $user
    New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) -RepetitionInterval (New-TimeSpan -Minutes 3)
)
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable `
    -ExecutionTimeLimit ([TimeSpan]::Zero) -MultipleInstances IgnoreNew
$principal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Limited
Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $triggers -Settings $settings -Principal $principal `
    -Description 'Keeps the Parking Messenger PC service (WhatsApp + ngrok) running while you are logged in.' -Force -ErrorAction Stop | Out-Null

# Older versions used a Run entry; remove it so the server isn't started twice.
Remove-ItemProperty -Path 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run' -Name 'ParkingMessengerServer' -ErrorAction SilentlyContinue

# Restart it under the task, so the task knows it's running (a copy started any other way would make every
# 3-minute start fail with "port busy").
Get-CimInstance Win32_Process -Filter "Name = 'node.exe'" | Where-Object { $_.CommandLine -like "*$dir*server.js*" } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }
Get-CimInstance Win32_Process -Filter "Name = 'ngrok.exe'" | Where-Object { $_.CommandLine -like "*$dir*ngrok.yml*" } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }
Start-Sleep -Seconds 2
Start-ScheduledTask -TaskName $taskName
Write-Host 'Parking Messenger server is set to run whenever you are logged in, and is running now.'
