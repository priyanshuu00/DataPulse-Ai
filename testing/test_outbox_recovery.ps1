$workspaceRoot = $PSScriptRoot
if ($workspaceRoot.EndsWith("testing")) {
    $workspaceRoot = Split-Path $workspaceRoot -Parent
}
Set-Location $workspaceRoot
$backendDir = Join-Path $workspaceRoot "backend"
$baseUri = "http://localhost:8081"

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

Write-Host "Starting API on port 8081..."
$apiPinfo = New-Object System.Diagnostics.ProcessStartInfo
$apiPinfo.FileName = "cmd.exe"
$apiPinfo.Arguments = "/c .\mvnw.cmd spring-boot:run -pl data-pulse-api -Dspring-boot.run.arguments=--server.port=8081"
$apiPinfo.WorkingDirectory = $backendDir
$apiPinfo.UseShellExecute = $false
$apiPinfo.CreateNoWindow = $true
$apiProc = [System.Diagnostics.Process]::Start($apiPinfo)

Write-Host "Starting Worker..."
$workerPinfo = New-Object System.Diagnostics.ProcessStartInfo
$workerPinfo.FileName = "cmd.exe"
$workerPinfo.Arguments = "/c .\mvnw.cmd spring-boot:run -pl data-pulse-worker"
$workerPinfo.WorkingDirectory = $backendDir
$workerPinfo.UseShellExecute = $false
$workerPinfo.CreateNoWindow = $true
$workerProc = [System.Diagnostics.Process]::Start($workerPinfo)

$apiUp = $false
$wait = 0
while ($wait -lt 60) {
    Start-Sleep -Seconds 2
    $wait += 2
    try {
        $code = & curl.exe -s -o NUL -w "%{http_code}" "$baseUri/actuator/health"
        if ($code -eq "200") {
            $apiUp = $true
            break
        }
    } catch {}
    Write-Host "  waiting for API health... (${wait}s)"
}

Write-Host "API Up: $apiUp"

# List all datasets
$datasets = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets"
Write-Host "Total Datasets found in persistent H2: $($datasets.Count)"
foreach ($d in $datasets) {
    Write-Host " - Dataset: $($d.name) ($($d.id))"
    $versions = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$($d.id)/versions"
    foreach ($v in $versions) {
        Write-Host "    Version: $($v.version) | Status: $($v.status) | Rows: $($v.rowCount) | SchemaId: $($v.schemaId)"
    }
}

# Wait 15 seconds to let OutboxEventPoller drain and Worker process
Write-Host "`nWaiting 15 seconds for Outbox poller to drain and Worker to process any pending items..."
Start-Sleep -Seconds 15

Write-Host "`nChecking datasets and versions after outbox poller run:"
foreach ($d in $datasets) {
    Write-Host " - Dataset: $($d.name) ($($d.id))"
    $versions = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$($d.id)/versions"
    foreach ($v in $versions) {
        Write-Host "    Version: $($v.version) | Status: $($v.status) | Rows: $($v.rowCount) | SchemaId: $($v.schemaId)"
        if ($v.status -eq "READY") {
            $schema = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$($d.id)/versions/$($v.id)/schema"
            Write-Host "       [SCHEMA OK] Columns: $($schema.columns.Count)"
            $preview = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$($d.id)/versions/$($v.id)/preview"
            Write-Host "       [PREVIEW OK] Rows: $($preview.rows.Count)"
            $recs = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$($d.id)/versions/$($v.id)/recommendations"
            $recsList = @($recs | Where-Object { $null -ne $_ })
            Write-Host "       [RECS OK] Rules: $($recsList.Count)"
        }
    }
}
