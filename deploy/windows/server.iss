; The installer of Enzign Archive Server for Windows (ADR 0030), made with Inno
; Setup 6. It installs for the signed-in person only. Build it with
; deploy/windows/build.ps1, which collects the files and passes the version.
#ifndef Version
  #error Pass /DVersion=1.2.3
#endif
#ifndef Files
  #error Pass /DFiles=folder with the collected files
#endif
#define Name "Enzign Archive Server"
#define Program "Enzign Archive Server.exe"

[Setup]
; Never change the ID: Windows and later installers find the program by it.
AppId={{7A6B2B0E-5C1D-4E57-9A0E-2D6C3F1B84A9}
AppName={#Name}
AppVersion={#Version}
AppVerName={#Name} {#Version}
AppPublisher=ENZIGN ENTERPRISES LLC
AppPublisherURL=https://ensignenterprises.com/projects/enzign-archive/
AppSupportURL=https://ensignenterprises.com/projects/enzign-archive/support/
DefaultDirName={localappdata}\Programs\{#Name}
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0.17763
DisableProgramGroupPage=yes
DisableDirPage=yes
DisableReadyPage=yes
WizardStyle=modern
SetupIconFile={#Files}\icon.ico
UninstallDisplayIcon={app}\icon.ico
Compression=lzma2
SolidCompression=yes
OutputBaseFilename=Enzign-Archive-Server-Windows
; The [Code] section stops the server itself, so that it can finish.
CloseApplications=no

[Tasks]
Name: firewall; Description: "Let phones on the home network connect (Windows asks for permission)"

[Files]
Source: "{#Files}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{autoprograms}\{#Name}"; Filename: "{app}\{#Program}"; IconFilename: "{app}\icon.ico"

[Registry]
; Starts at sign-in. People can turn it off under Startup apps in Settings.
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: string; ValueName: "{#Name}"; ValueData: """{app}\{#Program}"" -background"; Flags: uninsdeletevalue

[Run]
Filename: "{app}\{#Program}"; Description: "Set up {#Name}"; Flags: nowait postinstall skipifsilent
Filename: "{app}\{#Program}"; Parameters: "-background"; Flags: nowait skipifnotsilent

[Code]
const
  RuleName = 'name="{#Name}"';

function StopServer(): Boolean;
var
  Tray: String;
  Code: Integer;
begin
  Tray := ExpandConstant('{app}\{#Program}');
  Result := not FileExists(Tray) or
    (Exec(Tray, '-quit', '', SW_HIDE, ewWaitUntilTerminated, Code) and (Code = 0));
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  Result := '';
  if not StopServer() then
    Result := 'The running server could not be stopped. Choose Quit in its icon beside the clock, then try again.';
end;

function HasRule(): Boolean;
var
  Code: Integer;
begin
  Result := Exec(ExpandConstant('{sys}\netsh.exe'), 'advfirewall firewall show rule ' + RuleName, '', SW_HIDE, ewWaitUntilTerminated, Code) and (Code = 0);
end;

{ Only the home network: Windows calls it private. Saying no is fine, because
  phones can still connect away from home. }
procedure AddRule();
var
  Code: Integer;
begin
  ShellExec('runas', ExpandConstant('{sys}\netsh.exe'), 'advfirewall firewall add rule ' + RuleName +
    ' dir=in action=allow protocol=TCP localport=4533 profile=private remoteip=localsubnet', '', SW_HIDE, ewWaitUntilTerminated, Code);
end;

procedure CurStepChanged(CurStep: TSetupStep);
begin
  if (CurStep = ssPostInstall) and WizardIsTaskSelected('firewall') and not HasRule() then
    AddRule();
end;

function InitializeUninstall(): Boolean;
begin
  Result := StopServer();
  if not Result then
    MsgBox('The running server could not be stopped. Choose Quit in its icon beside the clock, then try again.', mbError, MB_OK);
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
var
  Code: Integer;
begin
  if (CurUninstallStep = usPostUninstall) and HasRule() then
    ShellExec('runas', ExpandConstant('{sys}\netsh.exe'), 'advfirewall firewall delete rule ' + RuleName, '', SW_HIDE, ewWaitUntilTerminated, Code);
end;
