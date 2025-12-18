<#
Smoke test for the launcher (non-interactive).
- Starts the server in foreground
- Waits for TCP port (default 43594)
- Starts `StartClient.bat --no-wait`
- Verifies a new `java` process started or the launcher logs contain CLIENT_START_SENT
- Cleans up (stops server process started by this script)

Usage: .\smoke-test.ps1 [-TimeoutSeconds 180] [-ServerPort 43594]
#>
[CmdletBinding()]
param(
    [int]$TimeoutSeconds = 180,
    [int]$ServerPort = 43594,
    [switch]$VerboseOutput
)

function Write-Log { param($m) Write-Host "[smoke-test] $m" }

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$serverLog = Join-Path $scriptDir 'server_foreground.log'
$launcherEntryLog = Join-Path $scriptDir 'launcher_entry.log'
$guthixLog = Join-Path $scriptDir 'guthix_run.log'

Write-Log "Starting server (foreground). Log: $serverLog"
# Start server in foreground; -PassThru gives us a Process object to kill later.
try {
    $startInfo = Start-Process -FilePath (Join-Path $scriptDir 'StartServer.bat') -ArgumentList '--foreground' -WorkingDirectory $scriptDir -PassThru -WindowStyle Hidden
} catch {
    Write-Log "Failed to start server: $_"
    exit 2
}
$serverProc = $startInfo

# Wait for port to accept connections
$deadline = (Get-Date).AddSeconds($TimeoutSeconds)
$found = $false
Write-Log "Waiting up to $TimeoutSeconds seconds for port $ServerPort to accept connections..."
while((Get-Date) -lt $deadline) {
    try {
        $tc = New-Object System.Net.Sockets.TcpClient
        $iar = $tc.BeginConnect('127.0.0.1',$ServerPort,$null,$null)
        if ($iar.AsyncWaitHandle.WaitOne(1000)) {
            if ($tc.Connected) { $tc.Close(); $found = $true; break }
        }
        $tc.Close()
    } catch {
        # ignore
    }
    Start-Sleep -Seconds 1
}

if (-not $found) {
    Write-Log "Timed out waiting for server port $ServerPort after $TimeoutSeconds seconds. See $serverLog for details."
    # attempt to dump last 200 lines of server log for diagnostics
    if (Test-Path $serverLog) { Get-Content $serverLog -Tail 200 | ForEach-Object { Write-Host $_ } }
    # Cleanup
    if ($serverProc -and -not $serverProc.HasExited) { try { $serverProc.Kill() } catch {} }
    exit 3
}

Write-Log "Server accepted connections on port $ServerPort - launching client (non-interactive)."
$t0 = Get-Date
# Launch client in non-interactive mode
try {
    Start-Process -FilePath (Join-Path $scriptDir 'StartClient.bat') -ArgumentList '--no-wait' -WorkingDirectory $scriptDir -WindowStyle Hidden | Out-Null
} catch {
    Write-Log "Failed to start client via StartClient.bat: $_"
    if ($serverProc -and -not $serverProc.HasExited) { try { $serverProc.Kill() } catch {} }
    exit 4
}

# Wait for client process to appear (java started after $t0)
$clientFound = $false
$clientDeadline = (Get-Date).AddSeconds(30)
while((Get-Date) -lt $clientDeadline) {
    try {
        $procs = Get-Process -Name java -ErrorAction SilentlyContinue
        if ($procs) {
            foreach ($p in $procs) {
                try {
                    if ($p.StartTime -gt $t0) { $clientFound = $true; break }
                } catch {
                    # Some processes may throw when reading StartTime; ignore
                }
            }
            if ($clientFound) { break }
        }
    } catch {
        # ignore
    }
    # Also check launcher logs for a marker
    if (Test-Path $launcherEntryLog) {
        $tail = Get-Content $launcherEntryLog -Tail 50 -ErrorAction SilentlyContinue
        if ($tail -match 'CLIENT_START_SENT') { $clientFound = $true; break }
    }
    if (Test-Path $guthixLog) {
        $tailG = Get-Content $guthixLog -Tail 50 -ErrorAction SilentlyContinue
        if ($tailG -match 'CLIENT_START_SENT') { $clientFound = $true; break }
    }
    Start-Sleep -Seconds 1
}

if ($clientFound) {
    Write-Log "Client appears to have started - smoke test PASSED [PASS]"
    # Cleanup server process
    if ($serverProc -and -not $serverProc.HasExited) { try { $serverProc.Kill() } catch {} }
    exit 0
} else {
    Write-Log "Client did not start within the timeout window - smoke test FAILED [FAIL]"
    # Dump last lines of launcher log for debugging
    if (Test-Path $launcherEntryLog) { Get-Content $launcherEntryLog -Tail 200 | ForEach-Object { Write-Host $_ } }
    if (Test-Path $guthixLog) { Get-Content $guthixLog -Tail 200 | ForEach-Object { Write-Host $_ } }
    if ($serverProc -and -not $serverProc.HasExited) { try { $serverProc.Kill() } catch {} }
    exit 5
}