# Step 4 Reliability Validation Script
$ErrorActionPreference = "Continue"

$workspaceRoot = $PSScriptRoot
if ($workspaceRoot.EndsWith("testing")) {
    $workspaceRoot = Split-Path $workspaceRoot -Parent
}
Set-Location $workspaceRoot
$env:MAVEN_OPTS = "-Xms128m -Xmx512m"
$baseUri = "http://localhost:8081"
$backendDir = Join-Path $workspaceRoot "backend"

Write-Host "================================================================="
Write-Host "         DataPulse AI - Step 4 Reliability Validation            "
Write-Host "================================================================="

$results = [ordered]@{}

function Assert-Check($testName, $condition, $details) {
    if ($condition) {
        Write-Host "  [PASS] $testName" -ForegroundColor Green
        $script:results[$testName] = "PASS"
    } else {
        Write-Host "  [FAIL] $testName - $details" -ForegroundColor Red
        $script:results[$testName] = "FAIL: $details"
    }
}

function Stop-PortProcess($port) {
    try {
        $lines = netstat -ano | Select-String ":$port\s+.*LISTENING"
        foreach ($line in $lines) {
            $tokens = ($line -split '\s+') | Where-Object { $_ -ne "" }
            if ($tokens.Count -ge 5) {
                $pidVal = [int]$tokens[-1]
                if ($pidVal -gt 0 -and $pidVal -ne $PID) {
                    Write-Host "Stopping process $pidVal on port $port..."
                    & taskkill.exe /F /T /PID $pidVal 2>$null
                    Stop-Process -Id $pidVal -Force -ErrorAction SilentlyContinue
                }
            }
        }
    } catch {}
}

function Check-Port($port) {
    try {
        $client = New-Object System.Net.Sockets.TcpClient
        $iar = $client.BeginConnect("127.0.0.1", $port, $null, $null)
        $wait = $iar.AsyncWaitHandle.WaitOne(500, $false)
        if ($wait -and $client.Connected) {
            $client.EndConnect($iar)
            $client.Close()
            return $true
        }
        $client.Close()
    } catch {}
    return $false
}

try {
    # -------------------------------------------------------------------------
    # Initial: Clean start of Kafka, API, and Worker with updated config
    # -------------------------------------------------------------------------
    Write-Host "`nStopping any existing processes on 8081, 8082, 9092..."
    Stop-PortProcess 8081
    Stop-PortProcess 8082
    Stop-PortProcess 9092
    Get-Process java -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
    Start-Sleep -Seconds 3
    Remove-Item (Join-Path $workspaceRoot "backend\data-pulse-api\.data\db\datapulse_db.lock.db") -Force -ErrorAction SilentlyContinue

    # Start Kafka on port 9092
    Write-Host "Starting Kafka broker on port 9092..."
    $kafkaPinfo = New-Object System.Diagnostics.ProcessStartInfo
    $kafkaPinfo.FileName = "cmd.exe"
    $kafkaLog = Join-Path $workspaceRoot "testing\kafka_step4_init.log"
    if (Test-Path $kafkaLog) { Remove-Item $kafkaLog -Force }
    $kafkaPinfo.Arguments = "/c set MAVEN_OPTS=-Xms64m -Xmx256m && .\mvnw.cmd exec:java -pl data-pulse-worker `"-Dexec.mainClass=com.datapulse.ai.worker.StandaloneKafkaBroker`" `"-Dexec.classpathScope=test`" `"-Dexec.jvmArgs=-Xms128m -Xmx256m`" > `"$kafkaLog`" 2>&1"
    $kafkaPinfo.WorkingDirectory = $backendDir
    $kafkaPinfo.UseShellExecute = $false
    $kafkaPinfo.CreateNoWindow = $true
    $kafkaProc = [System.Diagnostics.Process]::Start($kafkaPinfo)

    $kafkaReady = $false
    $waitK = 0
    while ($waitK -lt 30) {
        Start-Sleep -Seconds 1
        $waitK += 1
        if (Check-Port 9092) {
            $kafkaReady = $true
            break
        }
    }

    # Start API on port 8081
    Write-Host "Starting API on port 8081..."
    $apiLog = Join-Path $workspaceRoot "testing\api_step4.log"
    if (Test-Path $apiLog) { Remove-Item $apiLog -Force }
    $apiPinfo = New-Object System.Diagnostics.ProcessStartInfo
    $apiPinfo.FileName = "cmd.exe"
    $apiPinfo.Arguments = "/c set MAVEN_OPTS=-Xms64m -Xmx256m && .\mvnw.cmd spring-boot:run -pl data-pulse-api -Dspring-boot.run.main-class=com.datapulse.ai.api.DataPulseApplication `"-Dspring-boot.run.jvmArguments=-Xms256m -Xmx512m`" -Dspring-boot.run.arguments=`"--server.port=8081`" > `"$apiLog`" 2>&1"
    $apiPinfo.WorkingDirectory = $backendDir
    $apiPinfo.UseShellExecute = $false
    $apiPinfo.CreateNoWindow = $true
    $apiProc = [System.Diagnostics.Process]::Start($apiPinfo)

    # Wait for API health endpoint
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
    }

    # Start Worker after API is healthy
    Write-Host "Starting Worker..."
    $workerLog = Join-Path $workspaceRoot "testing\worker_step4.log"
    if (Test-Path $workerLog) { Remove-Item $workerLog -Force }
    $workerPinfo = New-Object System.Diagnostics.ProcessStartInfo
    $workerPinfo.FileName = "cmd.exe"
    $workerPinfo.Arguments = "/c set MAVEN_OPTS=-Xms64m -Xmx256m && .\mvnw.cmd spring-boot:run -pl data-pulse-worker -Dspring-boot.run.main-class=com.datapulse.ai.worker.DataPulseWorkerApplication `"-Dspring-boot.run.jvmArguments=-Xms384m -Xmx768m`" -Dspring-boot.run.arguments=`"--server.port=8082`" > `"$workerLog`" 2>&1"
    $workerPinfo.WorkingDirectory = $backendDir
    $workerPinfo.UseShellExecute = $false
    $workerPinfo.CreateNoWindow = $true
    $workerProc = [System.Diagnostics.Process]::Start($workerPinfo)

    $workerUp = $false
    $waitW = 0
    while ($waitW -lt 45) {
        Start-Sleep -Seconds 2
        $waitW += 2
        if (Test-Path $workerLog) {
            $workerContent = Get-Content $workerLog -Tail 15 -ErrorAction SilentlyContinue
            if ($workerContent -match "Started DataPulseWorkerApplication") {
                $workerUp = $true
                break
            }
        }
    }

    Assert-Check "4.0: Kafka, API, and Worker active" ($apiUp -and $kafkaReady -and $workerUp) "API=$apiUp, Kafka=$kafkaReady, Worker=$workerUp"

    # -------------------------------------------------------------------------
    # Part A: Stop Kafka temporarily & Upload during outage
    # -------------------------------------------------------------------------
    Write-Host "`n=== Part A: Stop Kafka Temporarily & Upload During Outage ==="
    
    # 1. Stop Kafka broker on port 9092
    Write-Host "Stopping Kafka broker on port 9092..."
    if ($kafkaProc -and -not $kafkaProc.HasExited) {
        & taskkill.exe /F /T /PID $kafkaProc.Id 2>$null
    }
    Stop-PortProcess 9092
    $port9092Listening = $true
    for ($i = 0; $i -lt 10; $i++) {
        Start-Sleep -Seconds 1
        $port9092Listening = Check-Port 9092
        if (-not $port9092Listening) { break }
    }
    Assert-Check "4.1: Kafka broker successfully stopped" (-not $port9092Listening) "Port 9092 is still listening"

    # 2. Register Dataset for offline upload
    $createBody = @{
        workspaceId = "55555555-5555-5555-5555-555555555555"
        dataSourceId = "66666666-6666-6666-6666-666666666666"
        name = "Step 4 Outbox Outage Recovery Dataset"
        description = "Testing outbox retention during broker downtime"
    } | ConvertTo-Json

    $ds = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets" -Method Post -Body $createBody -ContentType "application/json"
    $datasetId = $ds.id

    # 3. Upload dataset while Kafka is offline
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $outageCsv = "sensor_id,temperature,humidity,recorded_at`nS101,22.5,45.0,2026-05-01T12:00:00Z`nS102,23.1,44.2,2026-05-01T12:05:00Z`n"
    $outageFile = Join-Path $workspaceRoot "testing\step4_outage.csv"
    [System.IO.File]::WriteAllText($outageFile, $outageCsv, [System.Text.Encoding]::UTF8)

    $outageResp = & curl.exe -s -X POST "$baseUri/api/v1/datasets/$datasetId/versions" `
        -H "X-Processing-Mode: async" `
        -H "X-Correlation-ID: corr-step4-outage" `
        -H "X-Trace-ID: trace-step4-outage" `
        -F "file=@$outageFile"
    $sw.Stop()

    $outageVer = $outageResp | ConvertFrom-Json
    $outageVersionId = $outageVer.id

    Assert-Check "4.2: Upload succeeds with HTTP 201 when Kafka is offline" ($outageVersionId -ne $null) "Upload failed during outage"
    Assert-Check "4.3: Non-blocking response returned in < 5000ms" ($sw.ElapsedMilliseconds -lt 5000) "Upload took $($sw.ElapsedMilliseconds)ms"
    Assert-Check "4.4: Version status remains UPLOADED during outage" ($outageVer.status -eq "UPLOADED") "Status was $($outageVer.status)"

    # Give poller a moment while offline - version must still be UPLOADED
    Start-Sleep -Seconds 6
    $verCheck = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions"
    $offlineVer = $verCheck | Where-Object { $_.id -eq $outageVersionId }
    Assert-Check "4.5: Event remains unconsumed while broker is offline" ($offlineVer.status -eq "UPLOADED") "Status unexpectedly changed to $($offlineVer.status)"

    # -------------------------------------------------------------------------
    # Part B: Restart Kafka & Verify Outbox Poller Recovery
    # -------------------------------------------------------------------------
    Write-Host "`n=== Part B: Restart Kafka & Verify Outbox Poller Recovery ==="
    Write-Host "Restarting Kafka broker on port 9092..."
    $kafkaPinfo2 = New-Object System.Diagnostics.ProcessStartInfo
    $kafkaPinfo2.FileName = "cmd.exe"
    $kafkaLog2 = Join-Path $workspaceRoot "testing\kafka_restart.log"
    if (Test-Path $kafkaLog2) { Remove-Item $kafkaLog2 -Force }
    $kafkaPinfo2.Arguments = "/c set MAVEN_OPTS=-Xms64m -Xmx256m && .\mvnw.cmd exec:java -pl data-pulse-worker `"-Dexec.mainClass=com.datapulse.ai.worker.StandaloneKafkaBroker`" `"-Dexec.classpathScope=test`" `"-Dexec.jvmArgs=-Xms128m -Xmx256m`" > `"$kafkaLog2`" 2>&1"
    $kafkaPinfo2.WorkingDirectory = $backendDir
    $kafkaPinfo2.UseShellExecute = $false
    $kafkaPinfo2.CreateNoWindow = $true
    $kafkaProc2 = [System.Diagnostics.Process]::Start($kafkaPinfo2)

    # Wait for Kafka to bind port 9092
    $kafkaRestarted = $false
    $waitK = 0
    while ($waitK -lt 30) {
        Start-Sleep -Seconds 1
        $waitK += 1
        if (Check-Port 9092) {
            $kafkaRestarted = $true
            break
        }
    }
    Assert-Check "4.6: Kafka broker successfully restarted on port 9092" ($kafkaRestarted) "Failed to restart Kafka"
    Start-Sleep -Seconds 5

    # Wait for OutboxEventPoller to dispatch event and Worker to process to READY
    Write-Host "Waiting up to 60s for Outbox poller to dispatch and Worker to process to READY..."
    $recoveredVer = $null
    $waitR = 0
    while ($waitR -lt 60) {
        Start-Sleep -Seconds 3
        $waitR += 3
        $verCheck = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions"
        $targetVer = $verCheck | Where-Object { $_.id -eq $outageVersionId }
        if ($targetVer -and $targetVer.status -eq "READY") {
            $recoveredVer = $targetVer
            break
        }
        Write-Host "  waiting for outbox poller... status is: $($targetVer.status) (${waitR}s)"
    }

    Assert-Check "4.7: Outbox poller recovered event & Worker processed to READY" ($recoveredVer -and $recoveredVer.status -eq "READY") "Status was $($recoveredVer.status)"
    Assert-Check "4.8: Recovered dataset row count is 2" ($recoveredVer.rowCount -eq 2) "RowCount was $($recoveredVer.rowCount)"

    # -------------------------------------------------------------------------
    # Part C: Duplicate Event Handling (Idempotency)
    # -------------------------------------------------------------------------
    Write-Host "`n=== Part C: Duplicate Event Handling (Idempotency) ==="
    $dupJson = @{
        eventId = [System.Guid]::NewGuid().ToString()
        eventType = "DatasetVersionUploaded"
        eventVersion = "1.0"
        correlationId = "corr-step4-dup"
        traceId = "trace-step4-dup"
        source = "data-pulse-api"
        timestamp = (Get-Date).ToUniversalTime().ToString("yyyy-MM-ddTHH:mm:ss.fffZ")
        payload = @{
            datasetId = $datasetId
            versionId = $outageVersionId
            workspaceId = "55555555-5555-5555-5555-555555555555"
            objectKey = "datasets/55555555-5555-5555-5555-555555555555/$datasetId/$outageVersionId/2026/11/data.csv"
            checksum = "test-checksum"
        }
    } | ConvertTo-Json -Compress

    $dupFile = (Join-Path $workspaceRoot "testing\dup_event.json").Replace('\', '/')
    $utf8NoBom = New-Object System.Text.UTF8Encoding $false
    [System.IO.File]::WriteAllText($dupFile, $dupJson, $utf8NoBom)

    Write-Host "Publishing duplicate event directly to Kafka..."
    Push-Location $backendDir
    try {
        & .\mvnw.cmd exec:java -pl data-pulse-worker "-Dexec.mainClass=com.datapulse.ai.worker.KafkaEventSender" "-Dexec.classpathScope=test" "-Dexec.args=datapulse.datasets.events $datasetId $dupFile"
    } finally {
        Pop-Location
    }
    Start-Sleep -Seconds 5

    # Verify version remains READY and unchanged
    $dupVerCheck = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions"
    $dupTargetVer = $dupVerCheck | Where-Object { $_.id -eq $outageVersionId }
    Assert-Check "4.9: Duplicate event handled idempotently; version remains READY" ($dupTargetVer.status -eq "READY") "Status changed to $($dupTargetVer.status)"
    Assert-Check "4.10: Row count unchanged after duplicate event (2 rows)" ($dupTargetVer.rowCount -eq 2) "RowCount changed to $($dupTargetVer.rowCount)"

    # -------------------------------------------------------------------------
    # Part D: Restart API and Worker & Verify Dataset Persistence
    # -------------------------------------------------------------------------
    Write-Host "`n=== Part D: Restart API and Worker & Verify Dataset Persistence ==="
    Write-Host "Stopping API and Worker processes..."
    if ($apiProc -and -not $apiProc.HasExited) {
        & taskkill.exe /F /T /PID $apiProc.Id 2>$null
    }
    if ($workerProc -and -not $workerProc.HasExited) {
        & taskkill.exe /F /T /PID $workerProc.Id 2>$null
    }
    Stop-PortProcess 8081
    Stop-PortProcess 8082

    Start-Sleep -Seconds 3

    Write-Host "Restarting API on port 8081..."
    $apiLogRestart = Join-Path $workspaceRoot "testing\api_restart.log"
    if (Test-Path $apiLogRestart) { Remove-Item $apiLogRestart -Force }
    $apiPinfoR = New-Object System.Diagnostics.ProcessStartInfo
    $apiPinfoR.FileName = "cmd.exe"
    $apiPinfoR.Arguments = "/c set MAVEN_OPTS=-Xms64m -Xmx256m && .\mvnw.cmd spring-boot:run -pl data-pulse-api -Dspring-boot.run.main-class=com.datapulse.ai.api.DataPulseApplication `"-Dspring-boot.run.jvmArguments=-Xms256m -Xmx512m`" -Dspring-boot.run.arguments=`"--server.port=8081`" > `"$apiLogRestart`" 2>&1"
    $apiPinfoR.WorkingDirectory = $backendDir
    $apiPinfoR.UseShellExecute = $false
    $apiPinfoR.CreateNoWindow = $true
    $apiProcR = [System.Diagnostics.Process]::Start($apiPinfoR)

    $apiRestarted = $false
    $waitA = 0
    while ($waitA -lt 60) {
        Start-Sleep -Seconds 2
        $waitA += 2
        try {
            $code = & curl.exe -s -o NUL -w "%{http_code}" "$baseUri/actuator/health"
            if ($code -eq "200") {
                $apiRestarted = $true
                break
            }
        } catch {}
    }
    Assert-Check "4.11: API successfully restarted after shutdown" ($apiRestarted) "API failed to restart"

    # Query previously uploaded datasets
    $allDatasets = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets"
    Assert-Check "4.12: Previously uploaded datasets persist across restart" ($allDatasets.Count -ge 1 -and ($allDatasets | Where-Object { $_.id -eq $datasetId })) "Dataset count was $($allDatasets.Count)"

    # Query schema of the recovered dataset
    $persistedSchema = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions/$outageVersionId/schema"
    Assert-Check "4.13: Persisted schema intact after restart (4 columns)" ($persistedSchema.columns.Count -eq 4) "Column count was $($persistedSchema.columns.Count)"

    # Query preview of the recovered dataset
    $persistedPreview = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions/$outageVersionId/preview"
    Assert-Check "4.14: Persisted tabular preview intact after restart (2 rows)" ($persistedPreview.rows.Count -eq 2) "Preview rows count was $($persistedPreview.rows.Count)"

} finally {
    Remove-Item (Join-Path $workspaceRoot "testing\step4_outage.csv") -Force -ErrorAction SilentlyContinue
    Remove-Item (Join-Path $workspaceRoot "testing\dup_event.json") -Force -ErrorAction SilentlyContinue
}

Write-Host "`n================================================================="
Write-Host "                STEP 4 VALIDATION SUMMARY                        "
Write-Host "================================================================="
$total = $results.Count
$passed = ($results.Values | Where-Object { $_ -eq "PASS" }).Count
$failed = $total - $passed
Write-Host "Total Tests: $total"
Write-Host "Passed:      $passed" -ForegroundColor Green
if ($failed -gt 0) {
    Write-Host "Failed:      $failed" -ForegroundColor Red
} else {
    Write-Host "Failed:      0" -ForegroundColor Green
}
