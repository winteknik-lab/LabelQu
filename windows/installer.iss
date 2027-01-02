[Setup]
AppId={{6B7E2C4A-3F1D-4E8B-9A55-LABELQU00001}
AppName=LabelQu
AppVersion={#Version}
AppPublisher=LabelQu
DefaultDirName={autopf}\LabelQu
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
OutputDir=..\dist
OutputBaseFilename=LabelQu-Setup
SetupIconFile=app.ico
UninstallDisplayIcon={app}\LabelQu.exe
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
CloseApplications=yes

[Tasks]
Name: desktopicon; Description: "Buat ikon di Desktop"

[Files]
Source: "..\out\*"; DestDir: "{app}"; Excludes: "*.winmd,*.pdb,*.xml"; Flags: ignoreversion recursesubdirs

[Icons]
Name: "{autoprograms}\LabelQu"; Filename: "{app}\LabelQu.exe"
Name: "{autodesktop}\LabelQu"; Filename: "{app}\LabelQu.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\LabelQu.exe"; Description: "Jalankan LabelQu"; Flags: nowait postinstall skipifsilent

[Registry]
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueName: "LabelQu"; ValueType: none; Flags: dontcreatekey uninsdeletevalue
