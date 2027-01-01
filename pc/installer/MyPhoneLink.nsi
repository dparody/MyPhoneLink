Target amd64-unicode
Unicode true
Name "MyPhoneLink"
OutFile "${SETUP_OUTPUT}"
InstallDir "$LOCALAPPDATA\Programs\MyPhoneLink"
RequestExecutionLevel user
ManifestDPIAware true
SetCompressor /SOLID lzma

VIProductVersion "1.3.1.0"
VIAddVersionKey "ProductName" "MyPhoneLink"
VIAddVersionKey "ProductVersion" "1.3.1"
VIAddVersionKey "FileDescription" "MyPhoneLink Windows Setup"
VIAddVersionKey "FileVersion" "1.3.1.0"

!include "MUI2.nsh"
!define MUI_ICON "${APP_ICON}"
!define MUI_UNICON "${APP_ICON}"
!define MUI_ABORTWARNING
!define MUI_FINISHPAGE_RUN "$INSTDIR\MyPhoneLink.exe"
!define MUI_FINISHPAGE_RUN_TEXT "Open MyPhoneLink"
!define MUI_FINISHPAGE_RUN_NOTCHECKED
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"

!define RUNTIME_KEY "Software\Microsoft\EdgeUpdate\Clients\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}"
!define UNINSTALL_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\MyPhoneLink"

Var NativeArch

Function .onInit
  System::Call 'kernel32::IsWow64Process2(p -1, *i .r0, *i .r1)i.r2'
  StrCmp $2 0 unsupported
  IntOp $NativeArch $1 & 0xFFFF
  StrCmp $NativeArch 34404 supported
  StrCmp $NativeArch 43620 supported
unsupported:
  MessageBox MB_ICONSTOP "MyPhoneLink requires Windows 11 on an x64 or Arm64 computer." /SD IDOK
  Abort
supported:
FunctionEnd

Section "MyPhoneLink"
  SetShellVarContext current
  SetOutPath "$INSTDIR"
  ClearErrors
  StrCmp $NativeArch 43620 arm64
  File /oname=MyPhoneLink.exe "${APP_X64}"
  Goto installed
arm64:
  File /oname=MyPhoneLink.exe "${APP_ARM64}"
installed:
  IfErrors app_failed
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  CreateShortcut "$SMPROGRAMS\MyPhoneLink.lnk" "$INSTDIR\MyPhoneLink.exe"
  SetRegView 64
  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayName" "MyPhoneLink"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayVersion" "1.3.1"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "Publisher" "MyPhoneLink"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "DisplayIcon" "$INSTDIR\MyPhoneLink.exe"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "${UNINSTALL_KEY}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegDWORD HKCU "${UNINSTALL_KEY}" "NoModify" 1
  WriteRegDWORD HKCU "${UNINSTALL_KEY}" "NoRepair" 1

  SetRegView 32
  ReadRegStr $0 HKLM "${RUNTIME_KEY}" "pv"
  Call RuntimePresent
  StrCmp $0 1 done
  ReadRegStr $0 HKCU "${RUNTIME_KEY}" "pv"
  Call RuntimePresent
  StrCmp $0 1 done
  SetRegView 64
  ReadRegStr $0 HKLM "${RUNTIME_KEY}" "pv"
  Call RuntimePresent
  StrCmp $0 1 done
  ReadRegStr $0 HKCU "${RUNTIME_KEY}" "pv"
  Call RuntimePresent
  StrCmp $0 1 done

  DetailPrint "Installing Microsoft Edge WebView2 Runtime"
  InitPluginsDir
  File /oname=$PLUGINSDIR\MicrosoftEdgeWebview2Setup.exe "${WEBVIEW2_SETUP}"
  ClearErrors
  ExecWait '"$PLUGINSDIR\MicrosoftEdgeWebview2Setup.exe" /silent /install' $0
  IfErrors 0 +2
  StrCpy $0 "a launch error"
  StrCmp $0 0 done
  MessageBox MB_ICONEXCLAMATION "MyPhoneLink is installed. Microsoft Edge WebView2 Runtime setup returned $0. Install the WebView2 Runtime and then open MyPhoneLink from the Start menu." /SD IDOK
  Goto done

app_failed:
  MessageBox MB_ICONSTOP "MyPhoneLink could not be installed. Close other MyPhoneLink windows, then run Setup again." /SD IDOK
  SetErrorLevel 1
  Abort
done:
SectionEnd

Function RuntimePresent
  StrCmp $0 "" missing
  StrCmp $0 "0.0.0.0" missing
  StrCpy $0 1
  Return
missing:
  StrCpy $0 0
FunctionEnd

Section "Uninstall"
  SetShellVarContext current
  SetRegView 64
  ClearErrors
  Delete "$INSTDIR\MyPhoneLink.exe"
  IfErrors app_running
  Delete "$SMPROGRAMS\MyPhoneLink.lnk"
  DeleteRegKey HKCU "${UNINSTALL_KEY}"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
  Goto uninstalled

app_running:
  MessageBox MB_ICONEXCLAMATION "Close MyPhoneLink and run its uninstaller again." /SD IDOK
  SetErrorLevel 1
  Abort
uninstalled:
SectionEnd
