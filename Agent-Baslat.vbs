Option Explicit
Dim sh, fso, root, ps, q
Set sh = CreateObject("WScript.Shell")
Set fso = CreateObject("Scripting.FileSystemObject")
root = fso.GetParentFolderName(WScript.ScriptFullName)
q = Chr(34)
ps = sh.ExpandEnvironmentStrings("%SystemRoot%") & "\System32\WindowsPowerShell\v1.0\powershell.exe"
sh.Run q & ps & q & " -NoLogo -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File " & q & root & "\Agent-Launcher.ps1" & q, 0, False
