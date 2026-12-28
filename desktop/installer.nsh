!macro customInit
  nsExec::Exec 'taskkill /F /T /IM HarkLite.exe'
  nsExec::Exec 'taskkill /F /T /IM harklite-engine.exe'
  nsExec::Exec 'taskkill /F /T /IM harklite-node.exe'
  Sleep 1000
!macroend

!macro customUnInit
  nsExec::Exec 'taskkill /F /T /IM HarkLite.exe'
  nsExec::Exec 'taskkill /F /T /IM harklite-engine.exe'
  nsExec::Exec 'taskkill /F /T /IM harklite-node.exe'
  Sleep 1000
!macroend
