; Disinstallando Argos si tolgono anche le app che ha creato.
; Durante un aggiornamento restano dove sono.
!macro NSIS_HOOK_PREUNINSTALL
  ${If} $UpdateMode <> 1
    ExecWait '"$INSTDIR\${MAINBINARYNAME}.exe" --remove-all'
  ${EndIf}
!macroend
