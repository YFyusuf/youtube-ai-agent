$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$logDir = Join-Path $root 'logs'
$job = [IntPtr]::Zero
$mutex = $null
$ownsMutex = $false
$edge = $null
$profile = Join-Path $env:LOCALAPPDATA 'CuriosityStudio\EdgeProfile'
Add-Type -AssemblyName System.Windows.Forms
function Notify([string]$message) {
    [void][System.Windows.Forms.MessageBox]::Show($message, 'Curiosity Studio')
}
function PortOpen([int]$port) {
    $c = New-Object System.Net.Sockets.TcpClient
    try {
        $a = $c.BeginConnect('127.0.0.1', $port, $null, $null)
        if (-not $a.AsyncWaitHandle.WaitOne(250)) { return $false }
        $c.EndConnect($a)
        return $true
    } catch { return $false } finally { $c.Close() }
}
function EdgeWindows {
    $all = Get-CimInstance Win32_Process -Filter "Name='msedge.exe'"
    foreach ($p in $all) {
        if ($p.CommandLine -and $p.CommandLine.IndexOf($profile, [StringComparison]::OrdinalIgnoreCase) -ge 0 -and $p.CommandLine -notmatch '(?:^|\s)--type=') {
            $proc = Get-Process -Id $p.ProcessId -ErrorAction SilentlyContinue
            if ($proc -and $proc.MainWindowHandle -ne 0) { $proc.MainWindowHandle }
        }
    }
}
try {
    $mutex = New-Object System.Threading.Mutex($false, 'Local\CuriosityStudioAgentLauncher')
    try { $ownsMutex = $mutex.WaitOne(0) } catch [System.Threading.AbandonedMutexException] { $ownsMutex = $true }
    if (-not $ownsMutex) { Notify 'Curiosity Studio zaten baslatilmis.'; return }
    New-Item -ItemType Directory -Path $logDir -Force | Out-Null
    if ((Get-Service 'postgresql-x64-18').Status -ne 'Running') { throw 'PostgreSQL servisi calismiyor.' }
    foreach ($p in 8000,8080,4200) {
        if (PortOpen $p) { throw "Port $p zaten kullaniliyor. Eski Agent servislerini kapatip yeniden deneyin. Baska islemler kapatilmadi." }
    }
    $edgeExe = @("${env:ProgramFiles(x86)}\Microsoft\Edge\Application\msedge.exe", "$env:ProgramFiles\Microsoft\Edge\Application\msedge.exe") | Where-Object { Test-Path $_ } | Select-Object -First 1
    if (-not $edgeExe) { throw 'Microsoft Edge bulunamadi.' }
    $oldEdge = @(Get-CimInstance Win32_Process -Filter "Name='msedge.exe'" | Where-Object { $_.CommandLine -and $_.CommandLine.IndexOf($profile, [StringComparison]::OrdinalIgnoreCase) -ge 0 })
    if ($oldEdge.Count -gt 0) { throw 'Curiosity Studio Edge profili zaten kullaniliyor. Eski pencereyi kapatin veya Windows yeniden baslatin.' }
    Add-Type -TypeDefinition @'
using System;
using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Text;
public static class CuriosityJob {
    [StructLayout(LayoutKind.Sequential)] struct BASIC { public long a,b; public uint flags; public UIntPtr c,d; public uint e; public UIntPtr f; public uint g,h; }
    [StructLayout(LayoutKind.Sequential)] struct IO { public ulong a,b,c,d,e,f; }
    [StructLayout(LayoutKind.Sequential)] struct EXT { public BASIC basic; public IO io; public UIntPtr a,b,c,d; }
    [StructLayout(LayoutKind.Sequential, CharSet=CharSet.Unicode)] struct SI { public uint cb; public string a,b,c; public uint d,e,f,g,h,i,j,k; public ushort l,m; public IntPtr n,o,p,q; }
    [StructLayout(LayoutKind.Sequential)] struct PI { public IntPtr process,thread; public uint pid,tid; }
    [DllImport("kernel32.dll", SetLastError=true)] static extern IntPtr CreateJobObject(IntPtr a, string b);
    [DllImport("kernel32.dll", SetLastError=true)] static extern bool SetInformationJobObject(IntPtr j,int t,ref EXT info,uint len);
    [DllImport("kernel32.dll", SetLastError=true)] static extern bool AssignProcessToJobObject(IntPtr j,IntPtr p);
    [DllImport("kernel32.dll", CharSet=CharSet.Unicode, SetLastError=true)] static extern bool CreateProcess(string app,StringBuilder cmd,IntPtr a,IntPtr b,bool inherit,uint flags,IntPtr env,string dir,ref SI si,out PI pi);
    [DllImport("kernel32.dll", SetLastError=true)] static extern uint ResumeThread(IntPtr t);
    [DllImport("kernel32.dll", SetLastError=true)] static extern bool TerminateProcess(IntPtr p,uint code);
    [DllImport("kernel32.dll")] public static extern bool CloseHandle(IntPtr h);
    [DllImport("user32.dll")] public static extern bool IsWindow(IntPtr h);
    static void Fail() { throw new Win32Exception(Marshal.GetLastWin32Error()); }
    public static IntPtr Create() {
        IntPtr j=CreateJobObject(IntPtr.Zero,null); if(j==IntPtr.Zero) Fail();
        EXT x=new EXT(); x.basic.flags=0x2000;
        if(!SetInformationJobObject(j,9,ref x,(uint)Marshal.SizeOf(typeof(EXT)))) { int e=Marshal.GetLastWin32Error(); CloseHandle(j); throw new Win32Exception(e); }
        return j;
    }
    public static void Start(IntPtr j,string app,string cmd,string dir,bool consoleHidden) {
        SI si=new SI(); si.cb=(uint)Marshal.SizeOf(typeof(SI)); PI pi;
        uint flags=4; if(consoleHidden) flags|=0x08000000;
        if(!CreateProcess(app,new StringBuilder(cmd),IntPtr.Zero,IntPtr.Zero,false,flags,IntPtr.Zero,dir,ref si,out pi)) Fail();
        try {
            if(!AssignProcessToJobObject(j,pi.process)) Fail();
            if(ResumeThread(pi.thread)==0xffffffff) Fail();
        } catch { TerminateProcess(pi.process,1); throw; }
        finally { CloseHandle(pi.thread); CloseHandle(pi.process); }
    }
}
'@
    $job = [CuriosityJob]::Create()
    function StartService([string]$dir,[string]$command,[string]$log) {
        $cmd = '"' + $env:ComSpec + '" /d /c ' + $command + ' > "' + (Join-Path $logDir $log) + '" 2>&1'
        [CuriosityJob]::Start($job,$env:ComSpec,$cmd,(Join-Path $root $dir),$true)
    }
    StartService 'agent-backend' 'mvnw.cmd spring-boot:run' 'backend.log'
    StartService 'agent-python' '.venv\Scripts\python.exe -m uvicorn main:app --host 127.0.0.1 --port 8000' 'python.log'
    StartService 'agent-frontend' 'npm.cmd start -- --host 127.0.0.1' 'frontend.log'
    $until = (Get-Date).AddMinutes(3)
    do {
        $ready = (PortOpen 8000) -and (PortOpen 8080) -and (PortOpen 4200)
        if ($ready) { break }
        Start-Sleep -Seconds 2
    } while ((Get-Date) -lt $until)
    if (-not $ready) { throw 'Servisler hazir olmadi. logs klasorunu kontrol edin.' }
    $edgeCommand = '"' + $edgeExe + '" --user-data-dir="' + $profile + '" --no-first-run --disable-background-mode --app=http://localhost:4200'
    [CuriosityJob]::Start($job,$edgeExe,$edgeCommand,$root,$false)
    $until = (Get-Date).AddSeconds(45)
    $windows = @()
    do {
        $windows = @(EdgeWindows)
        if ($windows.Count -gt 0) { break }
        Start-Sleep -Seconds 1
    } while ((Get-Date) -lt $until)
    if ($windows.Count -eq 0) { throw 'Curiosity Studio uygulama penceresi bulunamadi.' }
    $missing = 0
    while ($missing -lt 3) {
        Start-Sleep -Seconds 1
        $current = @(EdgeWindows)
        if ($current.Count -gt 0) { $missing = 0 } else { $missing++ }
    }
} catch {
    $msg = $_.Exception.Message
    try { Add-Content -Path (Join-Path $logDir 'launcher.log') -Value "$(Get-Date -Format s) $msg" } catch {}
    Notify $msg
} finally {
    if ($job -ne [IntPtr]::Zero) { [void][CuriosityJob]::CloseHandle($job) }
    if ($ownsMutex) { $mutex.ReleaseMutex() }
    if ($mutex) { $mutex.Dispose() }
}
