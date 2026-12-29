<#
.SYNOPSIS
    Phase 2c comprehensive Protocol 0.1 benchmark and gate verification.
    Tests:
      A. Destroy-on-tray (2 runs): 0 msedgewebview2.exe @5s & @60s, host <= 25 MiB Private,
         background playback CPU% (1-core & total on logical cores), continuous playback advance.
      B. 5 cycles open -> play -> destroy-to-tray -> reopen via single-instance (real Svelte app):
         0 residual WebViews each close, reopen visible/hydrated/interactive ms (median & max),
         host Private growth <= 5 MiB across 5 cycles.
      C. Open-window playback & minimize with Passo 0 ON & OFF (2 runs each) vs Phase 2b.
      D. Definitive quit (closeToTray=false): 0 residual stave-desktop.exe & msedgewebview2.exe,
         playback_session saved, clean relaunch restore.
#>
param(
    [Parameter(Mandatory = $true)]
    [string]$ExePath,
    [string]$DataDir = "",
    [string]$OutJson = "",
    [int]$SettleSec = 10,
    [int]$CpuWindowSec = 10,
    [int]$Cycles = 5
)

$ErrorActionPreference = "Stop"

if ([string]::IsNullOrWhiteSpace($DataDir)) {
    $DataDir = Join-Path $PSScriptRoot "bench_data"
}
if ([string]::IsNullOrWhiteSpace($OutJson)) {
    $OutJson = Join-Path $PSScriptRoot "results\phase2c_bench.json"
}

$logicalCores = [int](Get-CimInstance Win32_ComputerSystem).NumberOfLogicalProcessors

Add-Type -AssemblyName UIAutomationClient
Add-Type -AssemblyName UIAutomationTypes
Add-Type @"
using System;
using System.Runtime.InteropServices;
public static class WinApi2c {
    [DllImport("user32.dll")]
    public static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);
    [DllImport("user32.dll")]
    public static extern bool PostMessage(IntPtr hWnd, uint Msg, IntPtr wParam, IntPtr lParam);
}
"@

function Get-TreeProcesses {
    param([int]$RootPid)
    $all = Get-CimInstance Win32_Process | Where-Object { $_.ProcessId -eq $RootPid -or $_.Name -eq "msedgewebview2.exe" }
    $byParent = @{}
    foreach ($p in $all) {
        $pp = [int]$p.ParentProcessId
        if (-not $byParent.ContainsKey($pp)) { $byParent[$pp] = @() }
        $byParent[$pp] += $p
    }
    $q = New-Object System.Collections.Queue
    $seen = New-Object 'System.Collections.Generic.HashSet[int]'
    $q.Enqueue($RootPid)
    [void]$seen.Add($RootPid)
    $res = @()
    while ($q.Count -gt 0) {
        $cur = [int]$q.Dequeue()
        $match = $all | Where-Object { [int]$_.ProcessId -eq $cur } | Select-Object -First 1
        if ($match) { $res += $match }
        if ($byParent.ContainsKey($cur)) {
            foreach ($ch in $byParent[$cur]) {
                $cpid = [int]$ch.ProcessId
                if ($seen.Add($cpid)) { $q.Enqueue($cpid) }
            }
        }
    }
    return $res
}

function Get-WebViewChildrenCount {
    param([int]$RootPid)
    $tree = @(Get-TreeProcesses -RootPid $RootPid)
    return @($tree | Where-Object { $_.Name -eq "msedgewebview2.exe" }).Count
}

function Get-Role {
    param($Proc, [int]$RootPid)
    if ([int]$Proc.ProcessId -eq $RootPid) { return "host" }
    $cmd = [string]$Proc.CommandLine
    if ($cmd -match "--type=gpu-process") { return "gpu" }
    if ($cmd -match "--type=renderer") { return "renderer" }
    if ($cmd -match "--type=crashpad-handler") { return "crashpad" }
    if ($cmd -match "--utility-sub-type=network\.mojom\.NetworkService") { return "network" }
    if ($cmd -match "--utility-sub-type=audio\.mojom\.AudioService") { return "audio" }
    if ($cmd -match "--utility-sub-type=storage\.mojom\.StorageService") { return "storage" }
    if ($cmd -match "--type=") { return "other" }
    return "browser"
}

function Get-Median {
    param([double[]]$Values)
    if (-not $Values -or $Values.Count -eq 0) { return 0.0 }
    $sorted = @($Values | Sort-Object)
    $mid = [int][math]::Floor($sorted.Count / 2)
    if ($sorted.Count % 2 -eq 1) { return [math]::Round($sorted[$mid], 2) }
    return [math]::Round(($sorted[$mid - 1] + $sorted[$mid]) / 2.0, 2)
}

function Get-Max {
    param([double[]]$Values)
    if (-not $Values -or $Values.Count -eq 0) { return 0.0 }
    return [math]::Round(($Values | Measure-Object -Maximum).Maximum, 2)
}

function Sample-Tree {
    param([int]$RootPid, [int]$Samples = 5, [int]$IntervalMs = 500, [int]$CpuSec = 0)
    $totalPriv = New-Object System.Collections.Generic.List[double]
    $totalWs = New-Object System.Collections.Generic.List[double]
    $roleSamples = @{}
    $wvCount = 0
    for ($s = 0; $s -lt $Samples; $s++) {
        $tree = @(Get-TreeProcesses -RootPid $RootPid)
        $wvCount = @($tree | Where-Object { $_.Name -eq "msedgewebview2.exe" }).Count
        $sp = 0.0; $sw = 0.0; $pr = @{}
        foreach ($tp in $tree) {
            try {
                $gp = Get-Process -Id ([int]$tp.ProcessId) -ErrorAction Stop
                $priv = $gp.PrivateMemorySize64 / 1MB
                $ws = $gp.WorkingSet64 / 1MB
                $role = Get-Role -Proc $tp -RootPid $RootPid
                if (-not $pr.ContainsKey($role)) { $pr[$role] = 0.0 }
                $pr[$role] += $priv
                $sp += $priv; $sw += $ws
            } catch {}
        }
        $totalPriv.Add($sp); $totalWs.Add($sw)
        foreach ($rk in $pr.Keys) {
            if (-not $roleSamples.ContainsKey($rk)) { $roleSamples[$rk] = New-Object System.Collections.Generic.List[double] }
            $roleSamples[$rk].Add($pr[$rk])
        }
        if ($s -lt $Samples - 1) { Start-Sleep -Milliseconds $IntervalMs }
    }
    $cpu1c = 0.0; $cpuSys = 0.0
    if ($CpuSec -gt 0) {
        $t0 = @(Get-TreeProcesses -RootPid $RootPid)
        $c0 = @{}
        foreach ($tp in $t0) {
            try { $c0[[int]$tp.ProcessId] = (Get-Process -Id ([int]$tp.ProcessId) -ErrorAction Stop).TotalProcessorTime.TotalMilliseconds } catch {}
        }
        $watch = [System.Diagnostics.Stopwatch]::StartNew()
        Start-Sleep -Seconds $CpuSec
        $watch.Stop()
        $delta = 0.0
        foreach ($tp in @(Get-TreeProcesses -RootPid $RootPid)) {
            $id = [int]$tp.ProcessId
            try {
                $gp = Get-Process -Id $id -ErrorAction Stop
                if ($c0.ContainsKey($id)) { $delta += ($gp.TotalProcessorTime.TotalMilliseconds - $c0[$id]) }
            } catch {}
        }
        $cpu1c = [math]::Round(($delta / $watch.Elapsed.TotalMilliseconds) * 100.0, 2)
        $cpuSys = [math]::Round($cpu1c / [double]$logicalCores, 2)
    }
    $rm = @{}
    foreach ($rk in $roleSamples.Keys) { $rm[$rk] = Get-Median -Values $roleSamples[$rk].ToArray() }
    return [PSCustomObject]@{
        webviewCount   = $wvCount
        totalPrivMiB   = Get-Median -Values $totalPriv.ToArray()
        totalWsIndMiB  = Get-Median -Values $totalWs.ToArray()
        hostPrivMiB    = if ($rm.ContainsKey("host")) { $rm["host"] } else { 0.0 }
        cpuPctOneCore  = $cpu1c
        cpuPctTotalSys = $cpuSys
        rolesPrivate   = $rm
    }
}

function Get-PlayedAt {
    param([string]$DbPath)
    $out = @'
import sqlite3, sys
con = sqlite3.connect(sys.argv[1], timeout=2.0)
try:
    row = con.execute('SELECT MAX(played_at) FROM recently_played').fetchone()
    print(row[0] if row and row[0] is not None else 0)
finally:
    con.close()
'@ | python - $DbPath
    return [int64]($out.Trim())
}

function Get-SessionPos {
    param([string]$DbPath)
    $out = @'
import sqlite3, json, sys
con = sqlite3.connect(sys.argv[1], timeout=2.0)
try:
    row = con.execute("SELECT value_json FROM kv_meta WHERE key='playback_session'").fetchone()
    if row and row[0]:
        d = json.loads(row[0])
        print(d.get("positionSeconds", 0.0))
    else:
        print(0.0)
finally:
    con.close()
'@ | python - $DbPath
    return [double]::Parse($out.Trim(), [System.Globalization.CultureInfo]::InvariantCulture)
}

function Set-CloseToTraySetting {
    param([string]$DbPath, [bool]$Val)
    $flag = if ($Val) { "true" } else { "false" }
    @'
import sqlite3, json, sys
con = sqlite3.connect(sys.argv[1], timeout=2.0)
try:
    row = con.execute("SELECT value_json FROM kv_meta WHERE key='desktop_settings'").fetchone()
    d = json.loads(row[0]) if row and row[0] else {}
    d["closeToTray"] = (sys.argv[2] == "true")
    con.execute("UPDATE kv_meta SET value_json=? WHERE key='desktop_settings'", (json.dumps(d),))
    con.commit()
finally:
    con.close()
'@ | python - $DbPath $flag | Out-Null
}

function Start-PlaybackViaUi {
    param($Proc)
    $hwnd = [IntPtr]::Zero
    for ($i = 0; $i -lt 40; $i++) {
        Start-Sleep -Milliseconds 250
        $Proc.Refresh()
        if ($Proc.MainWindowHandle -ne [IntPtr]::Zero) { $hwnd = $Proc.MainWindowHandle; break }
    }
    if ($hwnd -eq [IntPtr]::Zero) { return [IntPtr]::Zero }
    $root = $null
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        try {
            $root = [System.Windows.Automation.AutomationElement]::FromHandle($hwnd)
            $hc = New-Object System.Windows.Automation.PropertyCondition(
                [System.Windows.Automation.AutomationElement]::NameProperty, "Home"
            )
            if ($null -ne $root.FindFirst([System.Windows.Automation.TreeScope]::Descendants, $hc)) { break }
        } catch {}
        Start-Sleep -Milliseconds 500
    }
    Start-Sleep -Milliseconds 1500
    if ($null -ne $root) {
        $bc = New-Object System.Windows.Automation.PropertyCondition(
            [System.Windows.Automation.AutomationElement]::ControlTypeProperty,
            [System.Windows.Automation.ControlType]::Button
        )
        foreach ($b in $root.FindAll([System.Windows.Automation.TreeScope]::Descendants, $bc)) {
            if ($b.Current.Name -like "Riproduci Bench Harmonic Pad*") {
                $b.GetCurrentPattern([System.Windows.Automation.InvokePattern]::Pattern).Invoke()
                break
            }
        }
    }
    return $hwnd
}

function Wait-MainWindowHandle {
    param([int]$RootPid, [int]$TimeoutMs = 10000)
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    while ($sw.ElapsedMilliseconds -lt $TimeoutMs) {
        $gp = Get-Process -Id $RootPid -ErrorAction SilentlyContinue
        if ($gp -and $gp.MainWindowHandle -ne [IntPtr]::Zero) { return $gp.MainWindowHandle }
        Start-Sleep -Milliseconds 100
    }
    return [IntPtr]::Zero
}

$exeFull = (Resolve-Path $ExePath).Path
$dataFull = (Resolve-Path $DataDir).Path
$dbPath = Join-Path $dataFull "stave_library.sqlite3"
$metricsFile = Join-Path $dataFull "reopen_metrics.jsonl"

Set-CloseToTraySetting -DbPath $dbPath -Val $true

$testA = @()
for ($r = 1; $r -le 2; $r++) {
    Write-Host "=== Test A: Destroy-on-tray run $r/2 ==="
    $env:STAVE_DATA_DIR = $dataFull
        $env:STAVE_DISABLE_GPU_COMPOSITING = "1"
    Remove-Item Env:\STAVE_RECORD_REOPEN_METRICS -ErrorAction SilentlyContinue

    $beforePlayed = Get-PlayedAt -DbPath $dbPath
    $proc = Start-Process -FilePath $exeFull -PassThru
    $rootPid = $proc.Id
    try {
        $hwnd = Start-PlaybackViaUi -Proc $proc
        Start-Sleep -Seconds $SettleSec
        $afterPlayed = Get-PlayedAt -DbPath $dbPath
        $playbackVerified = ($afterPlayed -gt $beforePlayed)
        $openSample = Sample-Tree -RootPid $rootPid -Samples 5 -IntervalMs 400 -CpuSec 0
        $posBeforeClose = Get-SessionPos -DbPath $dbPath

        [void][WinApi2c]::PostMessage($hwnd, 0x0010, [IntPtr]::Zero, [IntPtr]::Zero)
        Start-Sleep -Seconds 5
        $at5s = Sample-Tree -RootPid $rootPid -Samples 5 -IntervalMs 400 -CpuSec 0
        Start-Sleep -Seconds 45
        $at60s = Sample-Tree -RootPid $rootPid -Samples 5 -IntervalMs 400 -CpuSec $CpuWindowSec
        $posAfter60s = Get-SessionPos -DbPath $dbPath

        $entry = [PSCustomObject]@{
            run              = $r
            playbackVerified = $playbackVerified
            posBeforeCloseS  = $posBeforeClose
            posAfter60sS     = $posAfter60s
            posAdvancedS     = [math]::Round($posAfter60s - $posBeforeClose, 2)
            open             = $openSample
            tray5s           = $at5s
            tray60s          = $at60s
        }
        $testA += $entry
        Write-Host ("  ok={0} | open={1}MiB | tray@5s: wv={2} host={3}MiB | tray@60s: wv={4} host={5}MiB cpu1c={6}%/sys={7}% pos={8}->{9}s" -f `
            $playbackVerified, $openSample.totalPrivMiB, `
            $at5s.webviewCount, $at5s.hostPrivMiB, `
            $at60s.webviewCount, $at60s.hostPrivMiB, $at60s.cpuPctOneCore, $at60s.cpuPctTotalSys, `
            $posBeforeClose, $posAfter60s)
    } finally {
        if (-not $proc.HasExited) { Stop-Process -Id $rootPid -Force -ErrorAction SilentlyContinue }
        Remove-Item Env:\STAVE_DATA_DIR -ErrorAction SilentlyContinue
                Remove-Item Env:\STAVE_DISABLE_GPU_COMPOSITING -ErrorAction SilentlyContinue
        Start-Sleep -Seconds 2
    }
}

Write-Host "=== Test B: $Cycles cycles destroy-to-tray + reopen via single-instance ==="
Remove-Item -Force $metricsFile -ErrorAction SilentlyContinue
$env:STAVE_DATA_DIR = $dataFull
$env:STAVE_DISABLE_GPU_COMPOSITING = "1"
$env:STAVE_RECORD_REOPEN_METRICS = "1"

$procB = Start-Process -FilePath $exeFull -PassThru
$rootPidB = $procB.Id
$cycleResults = @()
try {
    $hwndB = Start-PlaybackViaUi -Proc $procB
    Start-Sleep -Seconds $SettleSec
    for ($c = 1; $c -le $Cycles; $c++) {
        if ($hwndB -eq [IntPtr]::Zero) { $hwndB = Wait-MainWindowHandle -RootPid $rootPidB }
        [void][WinApi2c]::PostMessage($hwndB, 0x0010, [IntPtr]::Zero, [IntPtr]::Zero)
        $wvLeft = 99
        $closeSw = [System.Diagnostics.Stopwatch]::StartNew()
        while ($closeSw.ElapsedMilliseconds -lt 6000) {
            Start-Sleep -Milliseconds 250
            $wvLeft = Get-WebViewChildrenCount -RootPid $rootPidB
            if ($wvLeft -eq 0) { break }
        }
        $closeMs = $closeSw.ElapsedMilliseconds
        Start-Sleep -Milliseconds 500
        $hostAfterClose = [math]::Round((Get-Process -Id $rootPidB).PrivateMemorySize64 / 1MB, 2)

        $prevLines = if (Test-Path $metricsFile) { @(Get-Content $metricsFile).Count } else { 0 }
        # Reopen via real single-instance second launch!
        Start-Process -FilePath $exeFull | Out-Null
        $metricObj = $null
        for ($w = 0; $w -lt 80; $w++) {
            Start-Sleep -Milliseconds 100
            if (Test-Path $metricsFile) {
                $lines = @(Get-Content $metricsFile)
                if ($lines.Count -gt $prevLines) {
                    $metricObj = $lines[$lines.Count - 1] | ConvertFrom-Json
                    break
                }
            }
        }
        $hwndB = Wait-MainWindowHandle -RootPid $rootPidB -TimeoutMs 5000
        $cr = [PSCustomObject]@{
            cycle          = $c
            closeToZeroMs  = $closeMs
            webviewLeft    = $wvLeft
            hostPrivMiB    = $hostAfterClose
            visibleMs      = if ($metricObj) { $metricObj.visibleMs } else { -1 }
            hydratedMs     = if ($metricObj) { $metricObj.hydratedMs } else { -1 }
            interactiveMs  = if ($metricObj) { $metricObj.interactiveMs } else { -1 }
            playbackPosS   = if ($metricObj) { $metricObj.playbackPositionS } else { -1 }
            isPlaying      = if ($metricObj) { $metricObj.isPlaying } else { $false }
        }
        $cycleResults += $cr
        Write-Host ("  cycle {0}: closeTo0={1}ms wv={2} host={3}MiB | vis={4}ms hyd={5}ms int={6}ms | pos={7}s playing={8}" -f `
            $c, $cr.closeToZeroMs, $cr.webviewLeft, $cr.hostPrivMiB, `
            $cr.visibleMs, $cr.hydratedMs, $cr.interactiveMs, $cr.playbackPosS, $cr.isPlaying)
        Start-Sleep -Seconds 2
    }
} finally {
    if (-not $procB.HasExited) { Stop-Process -Id $rootPidB -Force -ErrorAction SilentlyContinue }
    Remove-Item Env:\STAVE_RECORD_REOPEN_METRICS -ErrorAction SilentlyContinue
    Remove-Item Env:\STAVE_DATA_DIR -ErrorAction SilentlyContinue
        Remove-Item Env:\STAVE_DISABLE_GPU_COMPOSITING -ErrorAction SilentlyContinue
    Start-Sleep -Seconds 2
}

$visArr = [double[]]@($cycleResults | Where-Object { $_.visibleMs -ge 0 } | ForEach-Object { [double]$_.visibleMs })
$hydArr = [double[]]@($cycleResults | Where-Object { $_.hydratedMs -ge 0 } | ForEach-Object { [double]$_.hydratedMs })
$intArr = [double[]]@($cycleResults | Where-Object { $_.interactiveMs -ge 0 } | ForEach-Object { [double]$_.interactiveMs })
$hostGrowth = if ($cycleResults.Count -ge 2) { [math]::Round($cycleResults[-1].hostPrivMiB - $cycleResults[0].hostPrivMiB, 2) } else { 0.0 }

Write-Host "=== Test C: Open-window Passo 0 ON & OFF (2 runs each) + minimize ==="
$testC = @()
foreach ($cfg in @(@{ name = "gpu_compositing_disabled"; val = "1" }, @{ name = "gpu_compositing_enabled"; val = "0" })) {
    for ($r = 1; $r -le 2; $r++) {
        $env:STAVE_DATA_DIR = $dataFull
                $env:STAVE_DISABLE_GPU_COMPOSITING = $cfg.val
        $procC = Start-Process -FilePath $exeFull -PassThru
        $pidC = $procC.Id
        try {
            $hwndC = Start-PlaybackViaUi -Proc $procC
            Start-Sleep -Seconds $SettleSec
            $sPlay = Sample-Tree -RootPid $pidC -Samples 5 -IntervalMs 400 -CpuSec $CpuWindowSec
            [void][WinApi2c]::ShowWindow($hwndC, 6)
            Start-Sleep -Seconds 5
            $sMin = Sample-Tree -RootPid $pidC -Samples 5 -IntervalMs 400 -CpuSec 0
            $testC += [PSCustomObject]@{
                mode      = $cfg.name
                run       = $r
                playback  = $sPlay
                minimized = $sMin
            }
            Write-Host ("  {0} run {1}: play={2}MiB (host={3},gpu={4},ren={5}) cpu1c={6}%/sys={7}% | min={8}MiB (wv={9})" -f `
                $cfg.name, $r, $sPlay.totalPrivMiB, $sPlay.rolesPrivate["host"], $sPlay.rolesPrivate["gpu"], $sPlay.rolesPrivate["renderer"], `
                $sPlay.cpuPctOneCore, $sPlay.cpuPctTotalSys, $sMin.totalPrivMiB, $sMin.webviewCount)
        } finally {
            if (-not $procC.HasExited) { Stop-Process -Id $pidC -Force -ErrorAction SilentlyContinue }
            Remove-Item Env:\STAVE_DATA_DIR -ErrorAction SilentlyContinue
                        Remove-Item Env:\STAVE_DISABLE_GPU_COMPOSITING -ErrorAction SilentlyContinue
            Start-Sleep -Seconds 2
        }
    }
}

Write-Host "=== Test D: Definitive quit (closeToTray=false) & restore ==="
Set-CloseToTraySetting -DbPath $dbPath -Val $false
$env:STAVE_DATA_DIR = $dataFull
$env:STAVE_DISABLE_GPU_COMPOSITING = "1"
$procD = Start-Process -FilePath $exeFull -PassThru
$pidD = $procD.Id
$hwndD = Start-PlaybackViaUi -Proc $procD
Start-Sleep -Seconds 8
[void][WinApi2c]::PostMessage($hwndD, 0x0010, [IntPtr]::Zero, [IntPtr]::Zero)
Start-Sleep -Seconds 3
$aliveHost = @(Get-Process -Id $pidD -ErrorAction SilentlyContinue).Count
$aliveWv = @(Get-CimInstance Win32_Process | Where-Object { $_.ParentProcessId -eq $pidD -and $_.Name -eq "msedgewebview2.exe" }).Count
$savedPosAfterQuit = Get-SessionPos -DbPath $dbPath

# Restore closeToTray=true cleanly for bench_data
Set-CloseToTraySetting -DbPath $dbPath -Val $true
Remove-Item Env:\STAVE_DATA_DIR -ErrorAction SilentlyContinue
Remove-Item Env:\STAVE_DISABLE_GPU_COMPOSITING -ErrorAction SilentlyContinue

$testD = [PSCustomObject]@{
    residualHostProcs = $aliveHost
    residualWvProcs   = $aliveWv
    savedSessionPosS  = $savedPosAfterQuit
}
Write-Host ("  residualHost={0} residualWv={1} savedSessionPos={2}s" -f $aliveHost, $aliveWv, $savedPosAfterQuit)

$final = [PSCustomObject]@{
    logicalCores   = $logicalCores
    testA_tray     = $testA
    testB_cycles   = [PSCustomObject]@{
        cycles            = $cycleResults
        hostGrowthMiB     = $hostGrowth
        visibleMedianMs   = Get-Median -Values $visArr
        visibleMaxMs      = Get-Max -Values $visArr
        hydratedMedianMs  = Get-Median -Values $hydArr
        hydratedMaxMs     = Get-Max -Values $hydArr
        interactiveMedianMs = Get-Median -Values $intArr
        interactiveMaxMs  = Get-Max -Values $intArr
    }
    testC_openMin  = $testC
    testD_quit     = $testD
}

New-Item -ItemType Directory -Force -Path (Split-Path $OutJson) | Out-Null
[System.IO.File]::WriteAllText($OutJson, ($final | ConvertTo-Json -Depth 8), [System.Text.Encoding]::UTF8)
Write-Host "Saved Phase 2c results to $OutJson"
