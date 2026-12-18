Unicode True
!include "MUI2.nsh"
!include "x64.nsh"
!include "LogicLib.nsh"
Name "Quickjot"
OutFile "${OUTPUT}"
RequestExecutionLevel user
InstallDir "$LOCALAPPDATA\Programs\Quickjot"
SetCompressor /SOLID lzma
SetCompressorDictSize 16
BrandingText "Quickjot  ${VERSION}"
VIProductVersion "${VERSION}.0"
VIAddVersionKey "ProductName" "Quickjot"
VIAddVersionKey "FileDescription" "Quickjot setup"
VIAddVersionKey "FileVersion" "${VERSION}"
VIAddVersionKey "ProductVersion" "${VERSION}"
VIAddVersionKey "LegalCopyright" "Quickjot contributors"
!define KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\Quickjot"
!define MUI_ICON "${APP}/Quickjot.ico"
!define MUI_UNICON "${APP}/Quickjot.ico"
!define MUI_ABORTWARNING
!define MUI_WELCOMEPAGE_TITLE "Quickjot"
!define MUI_WELCOMEPAGE_TEXT "Press Win + Space, type your idea and press Enter.$\r$\n$\r$\nIdeas are saved on this PC until you connect your Notion inbox. Quickjot starts quietly when you sign in.$\r$\n$\r$\nSetup installs Quickjot for your account only."
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_INSTFILES
!define MUI_FINISHPAGE_TITLE "Ready to capture"
!define MUI_FINISHPAGE_TEXT "Press Win + Space to jot something down. Choose the settings icon to connect Notion or see ideas waiting to sync."
!define MUI_FINISHPAGE_RUN "$INSTDIR\app\pythonw.exe"
!define MUI_FINISHPAGE_RUN_PARAMETERS "-m quickjot --settings"
!define MUI_FINISHPAGE_RUN_TEXT "Open Quickjot settings"
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

Function .onInit
  ${IfNot} ${RunningX64}
    MessageBox MB_ICONSTOP "Quickjot needs 64-bit Windows."
    Abort
  ${EndIf}
  StrCpy $INSTDIR "$LOCALAPPDATA\Programs\Quickjot"
FunctionEnd

!macro StopQuickjot
  ${If} ${FileExists} "$INSTDIR\app\quickjot\__main__.py"
    ExecWait '"$INSTDIR\app\pythonw.exe" -m quickjot --quit'
    Sleep 400
  ${EndIf}
!macroend

Section "Quickjot"
  SetShellVarContext current
  !insertmacro StopQuickjot
  SetOutPath "$INSTDIR\app"
  File /r "${APP}/*"
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  CreateShortcut "$SMPROGRAMS\Quickjot.lnk" "$INSTDIR\app\pythonw.exe" "-m quickjot" "$INSTDIR\app\Quickjot.ico"
  CreateShortcut "$SMSTARTUP\Quickjot.lnk" "$INSTDIR\app\pythonw.exe" "-m quickjot --background" "$INSTDIR\app\Quickjot.ico"
  WriteRegStr HKCU "${KEY}" "DisplayName" "Quickjot"
  WriteRegStr HKCU "${KEY}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "${KEY}" "DisplayIcon" "$INSTDIR\app\Quickjot.ico"
  WriteRegStr HKCU "${KEY}" "Publisher" "Quickjot"
  WriteRegStr HKCU "${KEY}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegDWORD HKCU "${KEY}" "NoModify" 1
  WriteRegDWORD HKCU "${KEY}" "NoRepair" 1
  Exec '"$INSTDIR\app\pythonw.exe" -m quickjot --background'
SectionEnd

Section "Uninstall"
  SetShellVarContext current
  StrCpy $INSTDIR "$LOCALAPPDATA\Programs\Quickjot"
  !insertmacro StopQuickjot
  Delete "$SMPROGRAMS\Quickjot.lnk"
  Delete "$SMSTARTUP\Quickjot.lnk"
  DeleteRegKey HKCU "${KEY}"
  ${If} ${FileExists} "$INSTDIR\app\quickjot\__main__.py"
    RMDir /r "$INSTDIR\app"
  ${EndIf}
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
SectionEnd
