<#
.SYNOPSIS
  Drive a Governor session on the Pixel over adb and pull its logs.

.EXAMPLE
  .\tools\session.ps1 start            # start a session (GPS speed)
  .\tools\session.ps1 start -Speed 3.0 # start with a fixed strap speed input (treadmill / standing test)
  .\tools\session.ps1 watch            # follow events live (Ctrl+C to stop watching)
  .\tools\session.ps1 stop             # stop and pull logs into .\logs\
  .\tools\session.ps1 install          # build, test and install the debug app
#>
param(
    [Parameter(Mandatory)][ValidateSet('start', 'watch', 'stop', 'pull', 'install')][string]$Action,
    [double]$Speed = -1,
    [string]$Mac = ''
)

# 'Continue': in Windows PowerShell 5.1 any stderr line from a native tool (gradle, adb) would otherwise abort the script.
$ErrorActionPreference = 'Continue'
$tools = Join-Path $env:USERPROFILE 'dev-tools'
$adb = Join-Path $tools 'android-sdk\platform-tools\adb.exe'
$pkg = 'xyz.haribuilds.governor'
$remote = "/sdcard/Android/data/$pkg/files/sessions"
$repo = Split-Path $PSScriptRoot -Parent

function Get-LatestSession { (& $adb shell ls $remote | Select-Object -Last 1).Trim() }

switch ($Action) {
    'install' {
        $env:JAVA_HOME = Join-Path $tools 'jdk21'
        $env:ANDROID_HOME = Join-Path $tools 'android-sdk'
        Push-Location $repo
        try {
            & .\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --console=plain -q
            if ($LASTEXITCODE -ne 0) { throw 'build or tests failed' }
            & $adb install -r app\build\outputs\apk\debug\app-debug.apk
            foreach ($p in 'BLUETOOTH_SCAN', 'BLUETOOTH_CONNECT', 'POST_NOTIFICATIONS', 'ACCESS_FINE_LOCATION') {
                & $adb shell pm grant $pkg "android.permission.$p"
            }
            & $adb shell cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow
            & $adb shell dumpsys deviceidle whitelist "+$pkg" | Out-Null
        } finally { Pop-Location }
    }
    'start' {
        $extra = @()
        if ($Speed -ge 0) { $extra += @('--es', 'speed', "$Speed") }
        if ($Mac) { $extra += @('--es', 'mac', $Mac) }
        & $adb shell am start-foreground-service -n "$pkg/.SpikeService" -a "$pkg.START" @extra
        Start-Sleep 2
        Write-Host "session $(Get-LatestSession) started"
    }
    'watch' {
        $s = Get-LatestSession
        Write-Host "following $s/events.csv (Ctrl+C to stop watching; the session keeps running)"
        & $adb shell "tail -n 30 -f $remote/$s/events.csv"
    }
    'stop' {
        & $adb shell am start-foreground-service -n "$pkg/.SpikeService" -a "$pkg.STOP"
        Start-Sleep 2
        & $PSCommandPath pull
    }
    'pull' {
        $s = Get-LatestSession
        $dest = Join-Path $repo 'logs'
        New-Item -ItemType Directory -Force $dest | Out-Null
        & $adb pull "$remote/$s" $dest | Out-Null
        Write-Host "pulled $s to $dest\$s"
        Get-ChildItem (Join-Path $dest $s) | Format-Table Name, Length
    }
}
