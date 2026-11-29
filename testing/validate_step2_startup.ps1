# Script to test Step 2: API and Worker startup, shared DB & storage verification
$ErrorActionPreference = "Continue"

$workspaceRoot = $PSScriptRoot
if ($workspaceRoot.EndsWith("testing")) {
    $workspaceRoot = Split-Path $workspaceRoot -Parent
}
Set-Location $workspaceRoot

function Stop-PortProcess($port) {
    try {
        $conns = Get-NetTCPConnection -LocalPort $port -ErrorAction SilentlyContinue
        if ($conns) {
            $pids = $conns | Select-Object -ExpandProperty OwningProcess -Unique
            foreach ($p in $pids) {
                if ($p -gt 0) {
                    Write-Host "Stopping process $p on port $port..."
                    Stop-Process -Id $p -Force -ErrorAction SilentlyContinue
                }
            }
        }
    } catch {}
}

Stop-PortProcess 8081
Stop-PortProcess 8082

$apiLog = Join-Path $workspaceRoot "testing\api_startup.log"
$workerLog = Join-Path $workspaceRoot "testing\worker_startup.log"
if (Test-Path $apiLog) { Remove-Item $apiLog -Force }
if (Test-Path $workerLog) { Remove-Item $workerLog -Force }

$backendDir = Join-Path $workspaceRoot "backend"

Write-Host "Starting DataPulse API on port 8081..."
$apiPinfo = New-Object System.Diagnostics.ProcessStartInfo
$apiPinfo.FileName = "cmd.exe"
$apiPinfo.Arguments = "/c mvnw.cmd spring-boot:run -pl data-pulse-api -Dspring-boot.run.arguments=--server.port=8081 > `"$apiLog`" 2>&1"
$apiPinfo.WorkingDirectory = $backendDir
$apiPinfo.UseShellExecute = $false
$apiPinfo.CreateNoWindow = $true
$apiProc = [System.Diagnostics.Process]::Start($apiPinfo)

Write-Host "Starting DataPulse Worker..."
$workerPinfo = New-Object System.Diagnostics.ProcessStartInfo
$workerPinfo.FileName = "cmd.exe"
$workerPinfo.Arguments = "/c mvnw.cmd spring-boot:run -pl data-pulse-worker > `"$workerLog`" 2>&1"
$workerPinfo.WorkingDirectory = $backendDir
$workerPinfo.UseShellExecute = $false
$workerPinfo.CreateNoWindow = $true
$workerProc = [System.Diagnostics.Process]::Start($workerPinfo)

Write-Host "Waiting up to 60s for API health endpoint (http://localhost:8081/actuator/health)..."
$apiUp = $false
$maxWait = 60
$elapsed = 0
while ($elapsed -lt $maxWait) {
    Start-Sleep -Seconds 2
    $elapsed += 2
    try {
        $code = & curl.exe -s -o NUL -w "%{http_code}" "http://localhost:8081/actuator/health"
        if ($code -eq "200") {
            $apiUp = $true
            break
        }
    } catch {}
    Write-Host "  waiting... (${elapsed}s elapsed)"
}

Write-Host "`nAPI Health status: $(if ($apiUp) {'UP (200 OK)'} else {'FAILED'})"
if ($apiUp) {
    $healthJson = & curl.exe -s "http://localhost:8081/actuator/health"
    Write-Host "Health JSON: $healthJson"
}

Start-Sleep -Seconds 10

Write-Host "`n=== API LOG INITIALIZATION ==="
if (Test-Path $apiLog) {
    Get-Content $apiLog | Select-String -Pattern "Configured persistent", "datapulse.storage.path", "Started DataPulseApplication", "Database already in use", "ERROR" | ForEach-Object { $_.Line }
}

Write-Host "`n=== WORKER LOG INITIALIZATION ==="
if (Test-Path $workerLog) {
    Get-Content $workerLog | Select-String -Pattern "Configured persistent", "datapulse.storage.path", "Started DataPulseWorkerApplication", "Database already in use", "ERROR" | ForEach-Object { $_.Line }
}

Write-Host "`n=== CHECKING FOR DATABASE LOCK ERRORS ==="
$apiDbLock = $false
$workerDbLock = $false
if (Test-Path $apiLog) {
    $lockLine = Get-Content $apiLog | Select-String -Pattern "Database already in use", "File locked"
    if ($lockLine) { $apiDbLock = $true; Write-Host "API DB Lock detected: $lockLine" }
}
if (Test-Path $workerLog) {
    $lockLine = Get-Content $workerLog | Select-String -Pattern "Database already in use", "File locked"
    if ($lockLine) { $workerDbLock = $true; Write-Host "Worker DB Lock detected: $lockLine" }
}
if (-not $apiDbLock -and -not $workerDbLock) {
    Write-Host "NO DATABASE LOCKS DETECTED. Shared H2 AUTO_SERVER=TRUE functioning correctly."
}

# Keep processes running for next steps or stop them if needed
