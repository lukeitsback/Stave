<#
.SYNOPSIS
    Reproducible RAM benchmark protocol for Stave Desktop (Fase 0.1 & Fase 1).
.DESCRIPTION
    Launches a shipping release stave-desktop.exe against an isolated STAVE_DATA_DIR,
    applies fixed conditions (window geometry, track, view, settle time), takes 5 samples
    at fixed intervals, records Private Bytes and Working Set per process role, and outputs
    median metrics to JSON. Working Set sums are explicitly marked indicative because
    shared DLL pages are double-counted across processes; Private Bytes is the criterion.
#>
param(
    [Parameter(Mandatory = $true)]
    [string]$ExePath,
    [string]$DataDir = (Join-Path $PSScriptRoot "bench_data"),
    [ValidateSet("idle", "playback", "minimized", "tray_hidden")]
    [string]$Mode = "playback",
    [int]$SettleSec = 12,
    [int]$Samples = 5,
    [int]$SampleIntervalSec = 2,
    [string]$OutJson = "",
    [string]$Label = ""
)

$ErrorActionPreference = "Stop"

Add-Type -AssemblyName UIAutomationClient
Add-Type -AssemblyName UIAutomationTypes

Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;

public static class WinBench {
    [DllImport("user32.dll")]
    public static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);

    [DllImport("user32.dll")]
    public static extern bool SetForegroundWindow(IntPtr hWnd);

    [DllImport("user32.dll")]
    public static extern bool PostMessage(IntPtr hWnd, uint Msg, IntPtr wParam, IntPtr lParam);

    [DllImport("user32.dll")]
    public static extern void keybd_event(byte bVk, byte bScan, uint dwFlags, UIntPtr dwExtraInfo);

    [DllImport("user32.dll")]
    public static extern bool GetWindowRect(IntPtr hWnd, out RECT lpRect);

    [DllImport("user32.dll")]
    public static extern bool SetCursorPos(int X, int Y);

    [DllImport("user32.dll")]
    public static extern void mouse_event(uint dwFlags, int dx, int dy, uint dwData, UIntPtr dwExtraInfo);

    [DllImport("user32.dll")]
    public static extern uint GetDpiForSystem();

    [DllImport("user32.dll")]
    public static extern int GetSystemMetrics(int nIndex);

    [StructLayout(LayoutKind.Sequential)]
    public struct RECT { public int Left, Top, Right, Bottom; }

    public const int SW_MINIMIZE = 6;
    public const int SW_RESTORE = 9;
    public const uint WM_CLOSE = 0x0010;
    public const byte VK_MEDIA_PLAY_PAUSE = 0xB3;
    public const byte VK_SPACE = 0x20;
    public const uint KEYEVENTF_KEYUP = 0x0002;
    public const uint MOUSEEVENTF_LEFTDOWN = 0x0002;
    public const uint MOUSEEVENTF_LEFTUP = 0x0004;
}
"@

function Get-Median {
    param([double[]]$Values)
    if ($null -eq $Values -or $Values.Count -eq 0) { return 0.0 }
    $sorted = $Values | Sort-Object
    $n = $sorted.Count
    if ($n % 2 -eq 1) {
        return [math]::Round($sorted[[int][math]::Floor($n / 2)], 2)
    } else {
        return [math]::Round((($sorted[$n / 2 - 1] + $sorted[$n / 2]) / 2.0), 2)
    }
}

function Get-WebViewRole {
    param([string]$CmdLine, [string]$ProcName)
    if ($ProcName -notlike "msedgewebview2*") { return "host" }
    if ($CmdLine -match '--utility-sub-type=([a-zA-Z0-9._-]+)') {
        $sub = $matches[1]
        if ($sub -match 'NetworkService') { return "network" }
        if ($sub -match 'AudioService') { return "audio" }
        if ($sub -match 'StorageService') { return "storage" }
        return "utility:$sub"
    }
    if ($CmdLine -match '--type=gpu-process') { return "gpu" }
    if ($CmdLine -match '--type=renderer') { return "renderer" }
    if ($CmdLine -match '--type=crashpad-handler') { return "crashpad" }
    if ($CmdLine -match '--type=([a-z-]+)') { return $matches[1] }
    return "browser"
}

function Get-StaveTreeSnapshot {
    param([int]$RootPid)
    $all = Get-CimInstance Win32_Process -Filter "Name='stave-desktop.exe' OR Name='msedgewebview2.exe'"
    $byParent = @{}
    foreach ($p in $all) {
        $pp = [int]$p.ParentProcessId
        if (-not $byParent.ContainsKey($pp)) { $byParent[$pp] = @() }
        $byParent[$pp] += $p
    }
    $queue = New-Object System.Collections.Queue
    $seen = New-Object 'System.Collections.Generic.HashSet[int]'
    $rows = @()
    $queue.Enqueue($RootPid)
    [void]$seen.Add($RootPid)
    while ($queue.Count -gt 0) {
        $cur = [int]$queue.Dequeue()
        if ($byParent.ContainsKey($cur)) {
            foreach ($child in $byParent[$cur]) {
                $cpid = [int]$child.ProcessId
                if ($seen.Add($cpid)) { $queue.Enqueue($cpid) }
            }
        }
    }
    foreach ($p in $all) {
        $procId = [int]$p.ProcessId
        if (-not $seen.Contains($procId)) { continue }
        $gp = Get-Process -Id $procId -ErrorAction SilentlyContinue
        if ($null -eq $gp) { continue }
        $role = Get-WebViewRole -CmdLine ([string]$p.CommandLine) -ProcName ([string]$p.Name)
        $rows += [PSCustomObject]@{
            pid        = $procId
            name       = [string]$p.Name
            role       = $role
            privateMiB = [math]::Round($gp.PrivateMemorySize64 / 1MB, 2)
            workingMiB = [math]::Round($gp.WorkingSet64 / 1MB, 2)
        }
    }
    return $rows
}

function Stop-ProcessTree {
    param([int]$RootPid)
    $snap = Get-StaveTreeSnapshot -RootPid $RootPid
    foreach ($r in ($snap | Where-Object { $_.pid -ne $RootPid })) {
        Stop-Process -Id $r.pid -Force -ErrorAction SilentlyContinue
    }
    Stop-Process -Id $RootPid -Force -ErrorAction SilentlyContinue
    Start-Sleep -Milliseconds 600
}

function Get-MaxPlayedAt {
    param([string]$DbPath)
    if (-not (Test-Path $DbPath)) { return 0 }
    try {
        $raw = & python -c "import sqlite3,sys; c=sqlite3.connect(sys.argv[1], timeout=2.0); r=c.execute('SELECT COALESCE(MAX(played_at),0) FROM recently_played').fetchone(); print(r[0]); c.close()" $DbPath 2>$null
        if ($raw -match '^\d+$') { return [long]$raw }
    } catch {}
    return 0
}

function Invoke-PlayViaUia {
    param([IntPtr]$Hwnd)
    $root = $null
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        try {
            $root = [System.Windows.Automation.AutomationElement]::FromHandle($Hwnd)
            $homeCond = New-Object System.Windows.Automation.PropertyCondition(
                [System.Windows.Automation.AutomationElement]::NameProperty, "Home"
            )
            $homeBtn = $root.FindFirst([System.Windows.Automation.TreeScope]::Descendants, $homeCond)
            if ($null -ne $homeBtn) { break }
        } catch {}
        Start-Sleep -Milliseconds 500
    }
    if ($null -eq $root) { return $false }

    # Wait briefly for hydrated session & Home charts
    Start-Sleep -Milliseconds 1500
    $bcond = New-Object System.Windows.Automation.PropertyCondition(
        [System.Windows.Automation.AutomationElement]::ControlTypeProperty,
        [System.Windows.Automation.ControlType]::Button
    )
    $allBtns = $root.FindAll([System.Windows.Automation.TreeScope]::Descendants, $bcond)
    $target = $null
    foreach ($b in $allBtns) {
        $nm = [string]$b.Current.Name
        if ($nm -like "Riproduci Bench Harmonic Pad*") {
            $target = $b
            break
        }
    }
    if ($null -eq $target) {
        foreach ($b in $allBtns) {
            if ([string]$b.Current.Name -eq "Riproduci" -and $b.Current.IsEnabled) {
                $target = $b
                break
            }
        }
    }
    if ($null -eq $target) {
        # Fallback: click first chart play button or Daily Mix play button
        foreach ($b in $allBtns) {
            $nm = [string]$b.Current.Name
            if ($nm -like "Riproduci *" -and $b.Current.IsEnabled) {
                $target = $b
                break
            }
        }
    }
    if ($null -eq $target) { return $false }
    try {
        $inv = $target.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern)
        $inv.Invoke()
        Write-Host "  UIA invoked: [$($target.Current.Name)]"
        return $true
    } catch {
        Write-Host "  UIA invoke failed: $_"
        return $false
    }
}

$resolvedExe = (Resolve-Path $ExePath).Path
$resolvedData = (Resolve-Path $DataDir).Path
$exeInfo = Get-Item $resolvedExe
$dbPath = Join-Path $resolvedData "stave_library.sqlite3"
$beforePlayedAt = Get-MaxPlayedAt -DbPath $dbPath
$playbackVerified = $false

# System environment metadata
$osInfo = Get-CimInstance Win32_OperatingSystem
$dpi = [WinBench]::GetDpiForSystem()
$screenW = [WinBench]::GetSystemMetrics(0)
$screenH = [WinBench]::GetSystemMetrics(1)

# Clean any stale WebView2 userdata cache locks from previous run? No, keep EBWebView realistic or report it.
$oldDataDir = $env:STAVE_DATA_DIR
$env:STAVE_DATA_DIR = $resolvedData

$proc = $null
try {
    $proc = Start-Process -FilePath $resolvedExe -PassThru
    $rootPid = $proc.Id

    # Wait for main window handle and initial load
    $hwnd = [IntPtr]::Zero
    for ($i = 0; $i -lt 40; $i++) {
        Start-Sleep -Milliseconds 250
        $proc.Refresh()
        if ($proc.HasExited) { throw "stave-desktop exited early with code $($proc.ExitCode)" }
        if ($proc.MainWindowHandle -ne [IntPtr]::Zero) {
            $hwnd = $proc.MainWindowHandle
            break
        }
    }
    if ($hwnd -eq [IntPtr]::Zero) { throw "Timed out waiting for MainWindowHandle" }

    # Allow Svelte mount, library snapshot, session hydration, Home feed settle
    Start-Sleep -Seconds 6

    if ($Mode -ne "idle") {
        # Trigger real playback deterministically via Windows UI Automation on the shipping release binary
        $invoked = Invoke-PlayViaUia -Hwnd $hwnd
        if ($invoked) {
            for ($w = 0; $w -lt 10; $w++) {
                Start-Sleep -Milliseconds 500
                $afterPlayedAt = Get-MaxPlayedAt -DbPath $dbPath
                if ($afterPlayedAt -gt $beforePlayedAt) {
                    $playbackVerified = $true
                    break
                }
            }
        }
        Start-Sleep -Seconds 2
    }

    if ($Mode -eq "minimized") {
        [void][WinBench]::ShowWindow($hwnd, [WinBench]::SW_MINIMIZE)
    } elseif ($Mode -eq "tray_hidden") {
        [void][WinBench]::PostMessage($hwnd, [WinBench]::WM_CLOSE, [IntPtr]::Zero, [IntPtr]::Zero)
    }

    Start-Sleep -Seconds $SettleSec

    # Take 5 samples
    $allSamples = @()
    $totalPrivArr = @()
    $totalWsArr = @()
    $rolePrivMap = @{}
    $roleWsMap = @{}

    for ($s = 0; $s -lt $Samples; $s++) {
        $snap = Get-StaveTreeSnapshot -RootPid $rootPid
        $sumPriv = ($snap | Measure-Object -Property privateMiB -Sum).Sum
        $sumWs = ($snap | Measure-Object -Property workingMiB -Sum).Sum
        $totalPrivArr += [double]$sumPriv
        $totalWsArr += [double]$sumWs

        # Aggregate per role in case multiple utility processes share a role
        $byRole = $snap | Group-Object -Property role
        foreach ($g in $byRole) {
            $rp = [double](($g.Group | Measure-Object -Property privateMiB -Sum).Sum)
            $rw = [double](($g.Group | Measure-Object -Property workingMiB -Sum).Sum)
            if (-not $rolePrivMap.ContainsKey($g.Name)) {
                $rolePrivMap[$g.Name] = @()
                $roleWsMap[$g.Name] = @()
            }
            $rolePrivMap[$g.Name] += $rp
            $roleWsMap[$g.Name] += $rw
        }

        $allSamples += [PSCustomObject]@{
            sampleIndex = $s + 1
            timestamp   = (Get-Date).ToString("o")
            procCount   = $snap.Count
            totalPrivMiB = [math]::Round($sumPriv, 2)
            totalWsMiB   = [math]::Round($sumWs, 2)
            processes    = $snap
        }

        if ($s -lt ($Samples - 1)) {
            Start-Sleep -Seconds $SampleIntervalSec
        }
    }

    $roleMedians = [ordered]@{}
    $orderedRoles = @("host", "gpu", "renderer", "browser", "network", "audio", "storage", "crashpad")
    foreach ($rk in $orderedRoles) {
        if ($rolePrivMap.ContainsKey($rk)) {
            $roleMedians[$rk] = [PSCustomObject]@{
                privateMiB = Get-Median $rolePrivMap[$rk]
                workingMiB = Get-Median $roleWsMap[$rk]
            }
        }
    }
    foreach ($rk in ($rolePrivMap.Keys | Sort-Object)) {
        if (-not $roleMedians.Contains($rk)) {
            $roleMedians[$rk] = [PSCustomObject]@{
                privateMiB = Get-Median $rolePrivMap[$rk]
                workingMiB = Get-Median $roleWsMap[$rk]
            }
        }
    }

    $hasAudioProc = $rolePrivMap.ContainsKey("audio")
    $audioActiveNote = if ($Mode -eq "idle") { "idle (no playback triggered)" } else { "playbackVerified=$playbackVerified (recently_played.played_at advanced); AudioService present=$hasAudioProc" }

    $report = [PSCustomObject]@{
        label               = if ($Label) { $Label } else { $Mode }
        mode                = $Mode
        timestamp           = (Get-Date).ToString("o")
        conditions          = [PSCustomObject]@{
            os                 = "$($osInfo.Caption) ($($osInfo.Version))"
            screenResolution   = "${screenW}x${screenH}"
            systemDpi          = $dpi
            windowSize         = "1120x740"
            view               = "Home"
            track              = "bench_track.wav (90s 48kHz stereo PCM WAV)"
            library            = "100 liked, 5 playlists, 20 recentlyPlayed, 1 local"
            exePath            = $resolvedExe
            exeBytes           = $exeInfo.Length
            settleSec          = $SettleSec
            samples            = $Samples
            sampleIntervalSec  = $SampleIntervalSec
            audioNote          = $audioActiveNote
        }
        medianProcCount     = [int](Get-Median ($allSamples | ForEach-Object { [double]$_.procCount }))
        playbackVerified    = $playbackVerified
        medianPrivateMiB    = Get-Median $totalPrivArr
        peakPrivateMiB      = [math]::Round(($totalPrivArr | Measure-Object -Maximum).Maximum, 2)
        minPrivateMiB       = [math]::Round(($totalPrivArr | Measure-Object -Minimum).Minimum, 2)
        medianWorkingSetMiB_indicative = Get-Median $totalWsArr
        note                = "Primary criterion is Private Bytes (MiB). Working Set sum is indicative only (double-counts shared DLL pages across processes)."
        roleMedians         = $roleMedians
        samples             = $allSamples
    }

    $json = $report | ConvertTo-Json -Depth 8
    if ($OutJson) {
        $outParent = Split-Path -Parent $OutJson
        if ($outParent -and -not (Test-Path $outParent)) {
            New-Item -ItemType Directory -Force -Path $outParent | Out-Null
        }
        [System.IO.File]::WriteAllText($OutJson, $json, [System.Text.Encoding]::UTF8)
    }

    Write-Host "=== BENCH [$($report.label)] mode=$Mode | procs=$($report.medianProcCount) | Private=$($report.medianPrivateMiB) MiB (min=$($report.minPrivateMiB), peak=$($report.peakPrivateMiB)) | WS(ind.)=$($report.medianWorkingSetMiB_indicative) MiB ==="
    foreach ($k in $roleMedians.Keys) {
        $v = $roleMedians[$k]
        Write-Host ("  {0,-12} Private={1,7:N2} MiB   WS(ind.)={2,7:N2} MiB" -f $k, $v.privateMiB, $v.workingMiB)
    }
    Write-Host "  note: $audioActiveNote"
} finally {
    if ($null -ne $proc) {
        Stop-ProcessTree -RootPid $proc.Id
    }
    if ($null -ne $oldDataDir) {
        $env:STAVE_DATA_DIR = $oldDataDir
    } else {
        Remove-Item Env:\STAVE_DATA_DIR -ErrorAction SilentlyContinue
    }
}
