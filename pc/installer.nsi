Unicode true
!include MUI2.nsh
Name "SeriesHub"
OutFile "dist\HanaganSheli-Setup.exe"
InstallDir "$LOCALAPPDATA\Programs\HanaganSheli"
RequestExecutionLevel user
SetCompressor /SOLID lzma
ManifestDPIAware true
!define MUI_ICON "dist\icon.ico"
!define MUI_UNICON "dist\icon.ico"
!define MUI_FINISHPAGE_RUN "$INSTDIR\HanaganSheli.exe"
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "Hebrew"
!define KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\HanaganSheli"
Section
  Delete "$DESKTOP\הנגן שלי.lnk"
  Delete "$SMPROGRAMS\הנגן שלי.lnk"
  nsExec::Exec 'taskkill /F /IM HanaganSheli.exe'
  Sleep 500
  SetOutPath "$INSTDIR"
  File /r "dist\win-unpacked\*"
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  CreateShortcut "$DESKTOP\SeriesHub.lnk" "$INSTDIR\HanaganSheli.exe"
  CreateShortcut "$SMPROGRAMS\SeriesHub.lnk" "$INSTDIR\HanaganSheli.exe"
  WriteRegStr HKCU "${KEY}" "DisplayName" "SeriesHub"
  WriteRegStr HKCU "${KEY}" "DisplayVersion" "2"
  WriteRegStr HKCU "${KEY}" "DisplayIcon" "$INSTDIR\HanaganSheli.exe"
  WriteRegStr HKCU "${KEY}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
SectionEnd
Section Uninstall
  nsExec::Exec 'taskkill /F /IM HanaganSheli.exe'
  Sleep 500
  Delete "$DESKTOP\SeriesHub.lnk"
  Delete "$SMPROGRAMS\SeriesHub.lnk"
  Delete "$DESKTOP\הנגן שלי.lnk"
  Delete "$SMPROGRAMS\הנגן שלי.lnk"
  RMDir /r "$LOCALAPPDATA\Programs\HanaganSheli"
  RMDir /r "$APPDATA\HanaganSheli"
  DeleteRegKey HKCU "${KEY}"
SectionEnd
