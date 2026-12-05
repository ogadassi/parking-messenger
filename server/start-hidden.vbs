' Runs the Parking Messenger server with no window (used by the scheduled task at Windows login).
' Waits for the server and passes on its exit code, so the task can restart it if it crashes.
Set fso = CreateObject("Scripting.FileSystemObject")
dir = fso.GetParentFolderName(WScript.ScriptFullName)
Set sh = CreateObject("WScript.Shell")
sh.CurrentDirectory = dir
code = sh.Run("node """ & dir & "\server.js""", 0, True)
WScript.Quit code
