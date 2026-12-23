#ifndef AppVersion
  #define AppVersion "1.0.0"
#endif
#ifndef RepoRoot
  #define RepoRoot "..\.."
#endif
#ifndef ExePath
  #define ExePath RepoRoot + "\dist\DeckPad-v" + AppVersion + "-Windows-x64.exe"
#endif
#ifndef OutputDir
  #define OutputDir RepoRoot + "\dist_release"
#endif
#ifndef OutputBase
  #define OutputBase "DeckPad-v" + AppVersion + "-Windows-x64-Setup"
#endif

[Setup]
AppId={{8F54A3E1-9F1B-4D72-A661-3F9A8A1A9201}
AppName=DeckPad Companion
AppVersion={#AppVersion}
AppPublisher=MayankSutradhar0305
AppPublisherURL=https://github.com/MayankSutradhar0305/DeckPad
DefaultDirName={autopf}\DeckPad
DefaultGroupName=DeckPad
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
OutputDir={#OutputDir}
OutputBaseFilename={#OutputBase}
SetupIconFile={#RepoRoot}\companion\assets\deckpad.ico
UninstallDisplayIcon={app}\DeckPad.exe
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
CloseApplications=yes

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "Create a Desktop shortcut (recommended for 1-click launch)"; GroupDescription: "Shortcuts:"
Name: "startupicon"; Description: "Start DeckPad minimized in system tray when signing in to Windows"; GroupDescription: "Startup:"; Flags: unchecked

[Files]
Source: "{#ExePath}"; DestDir: "{app}"; DestName: "DeckPad.exe"; Flags: ignoreversion

[Icons]
Name: "{group}\DeckPad Companion"; Filename: "{app}\DeckPad.exe"
Name: "{group}\Uninstall DeckPad"; Filename: "{uninstallexe}"
Name: "{autodesktop}\DeckPad"; Filename: "{app}\DeckPad.exe"; Tasks: desktopicon
Name: "{userstartup}\DeckPad"; Filename: "{app}\DeckPad.exe"; Parameters: "--background"; Tasks: startupicon

[Run]
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=""DeckPad Companion"""; Flags: runhidden; Check: IsAdminInstallMode
Filename: "netsh"; Parameters: "advfirewall firewall add rule name=""DeckPad Companion"" dir=in action=allow program=""{app}\DeckPad.exe"" enable=yes profile=private,domain"; Flags: runhidden; Check: IsAdminInstallMode
Filename: "{app}\DeckPad.exe"; Description: "Launch DeckPad Companion now (shows pairing QR code)"; Flags: nowait postinstall skipifsilent

[UninstallRun]
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=""DeckPad Companion"""; Flags: runhidden; RunOnceId: "DeckPadFirewallCleanup"; Check: IsAdminInstallMode
