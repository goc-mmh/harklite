' HarkLite launcher: engine + app ko chhupe window mein chalata hai,
' phir ise apni alag window (app mode) mein kholta hai.
Option Explicit
Dim sh, fso, root, http, ok, i, url, edge, chrome
Set sh = CreateObject("WScript.Shell")
Set fso = CreateObject("Scripting.FileSystemObject")
root = fso.GetParentFolderName(fso.GetParentFolderName(WScript.ScriptFullName))
url = "http://localhost:3000"

Function IsUp(u)
  On Error Resume Next
  Dim h : Set h = CreateObject("MSXML2.ServerXMLHTTP.6.0")
  h.setTimeouts 1000, 1000, 1000, 1000
  h.open "GET", u, False
  h.send
  IsUp = (Err.Number = 0 And h.status = 200)
  On Error GoTo 0
End Function

If Not IsUp(url & "/api/health") Then
  sh.Run "cmd /c """ & root & "\windows\run-hidden.bat""", 0, False
  ok = False
  For i = 1 To 90
    WScript.Sleep 1000
    If IsUp(url & "/api/health") Then ok = True : Exit For
  Next
  If Not ok Then
    MsgBox "HarkLite start nahi ho saka. Pehle windows\1-Install-HarkLite.bat chalayein, ya logs\ folder dekhein.", 16, "HarkLite"
    WScript.Quit 1
  End If
End If

edge = sh.ExpandEnvironmentStrings("%ProgramFiles(x86)%") & "\Microsoft\Edge\Application\msedge.exe"
If Not fso.FileExists(edge) Then edge = sh.ExpandEnvironmentStrings("%ProgramFiles%") & "\Microsoft\Edge\Application\msedge.exe"
chrome = sh.ExpandEnvironmentStrings("%ProgramFiles%") & "\Google\Chrome\Application\chrome.exe"
If fso.FileExists(edge) Then
  sh.Run """" & edge & """ --app=" & url, 1, False
ElseIf fso.FileExists(chrome) Then
  sh.Run """" & chrome & """ --app=" & url, 1, False
Else
  sh.Run url, 1, False
End If
