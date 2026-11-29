# Comprehensive E2E Validation Script for Step 3 and Step 4
$ErrorActionPreference = "Continue"

$workspaceRoot = $PSScriptRoot
if ($workspaceRoot.EndsWith("testing")) {
    $workspaceRoot = Split-Path $workspaceRoot -Parent
}
Set-Location $workspaceRoot
$baseUri = "http://localhost:8081"

Write-Host "================================================================="
Write-Host "  DataPulse AI - Step 3 & Step 4 Live E2E Pipeline Validation    "
Write-Host "================================================================="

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

# Ensure API (8081) and Worker are started
Stop-PortProcess 8081

$backendDir = Join-Path $workspaceRoot "backend"
$apiLog = Join-Path $workspaceRoot "testing\api_step3.log"
$workerLog = Join-Path $workspaceRoot "testing\worker_step3.log"
if (Test-Path $apiLog) { Remove-Item $apiLog -Force }
if (Test-Path $workerLog) { Remove-Item $workerLog -Force }

Write-Host "`n[1] Starting API on port 8081..."
$apiPinfo = New-Object System.Diagnostics.ProcessStartInfo
$apiPinfo.FileName = "cmd.exe"
$apiPinfo.Arguments = "/c mvnw.cmd spring-boot:run -pl data-pulse-api -Dspring-boot.run.arguments=--server.port=8081 > `"$apiLog`" 2>&1"
$apiPinfo.WorkingDirectory = $backendDir
$apiPinfo.UseShellExecute = $false
$apiPinfo.CreateNoWindow = $true
$apiProc = [System.Diagnostics.Process]::Start($apiPinfo)

Write-Host "[2] Starting Worker..."
$workerPinfo = New-Object System.Diagnostics.ProcessStartInfo
$workerPinfo.FileName = "cmd.exe"
$workerPinfo.Arguments = "/c mvnw.cmd spring-boot:run -pl data-pulse-worker > `"$workerLog`" 2>&1"
$workerPinfo.WorkingDirectory = $backendDir
$workerPinfo.UseShellExecute = $false
$workerPinfo.CreateNoWindow = $true
$workerProc = [System.Diagnostics.Process]::Start($workerPinfo)

Write-Host "Waiting up to 60s for API health endpoint (http://localhost:8081/actuator/health)..."
$apiUp = $false
$elapsed = 0
while ($elapsed -lt 60) {
    Start-Sleep -Seconds 2
    $elapsed += 2
    try {
        $code = & curl.exe -s -o NUL -w "%{http_code}" "$baseUri/actuator/health"
        if ($code -eq "200") {
            $apiUp = $true
            break
        }
    } catch {}
    Write-Host "  waiting... (${elapsed}s elapsed)"
}

if (-not $apiUp) {
    Write-Host "[ERROR] API failed to start. Tail of $apiLog :"
    if (Test-Path $apiLog) { Get-Content $apiLog -Tail 30 | Write-Host }
    exit 1
}
Write-Host "[SUCCESS] API is UP on port 8081."

# Give worker a moment to register Kafka consumer group
Start-Sleep -Seconds 5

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

try {
    # =========================================================================
    # STEP 3A: End-to-End CSV Processing
    # =========================================================================
    Write-Host "`n=== STEP 3A: End-to-End CSV Processing ==="
    
    # 1. Register Dataset
    $createBody = @{
        workspaceId = "33333333-3333-3333-3333-333333333333"
        dataSourceId = "44444444-4444-4444-4444-444444444444"
        name = "Step3 E2E CSV Test Dataset"
        description = "Live async ingestion testing through Kafka and Worker"
    } | ConvertTo-Json
    
    $ds = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets" -Method Post -Body $createBody -ContentType "application/json"
    $datasetId = $ds.id
    Assert-Check "3.1: Dataset registered successfully" ($datasetId -ne $null) "Dataset ID was null"

    # 2. Upload CSV using async processing mode
    $csvData = "id,username,score,is_verified,registered_at`n101,alex,94.5,true,2026-03-01T08:00:00Z`n102,maria,88.0,false,2026-03-02T09:30:00Z`n103,david,99.2,true,2026-03-03T11:15:00Z`n"
    $csvFile = Join-Path $workspaceRoot "testing\step3_test.csv"
    [System.IO.File]::WriteAllText($csvFile, $csvData, [System.Text.Encoding]::UTF8)

    $asyncUploadResp = & curl.exe -s -X POST "$baseUri/api/v1/datasets/$datasetId/versions" `
        -H "X-Processing-Mode: async" `
        -H "X-Correlation-ID: corr-step3-csv" `
        -H "X-Trace-ID: trace-step3-csv" `
        -F "file=@$csvFile"
    $csvVer = $asyncUploadResp | ConvertFrom-Json
    $csvVersionId = $csvVer.id

    # 3. Confirm version initially becomes UPLOADED
    Assert-Check "3.2: Async upload initially returns status UPLOADED" ($csvVer.status -eq "UPLOADED") "Status was $($csvVer.status)"
    Assert-Check "3.3: Schema inference deferred in async mode" ($null -eq $csvVer.schemaId) "SchemaId was not null"

    # 4. Wait for Kafka event publishing and Worker processing to transition status to READY
    Write-Host "Waiting up to 30s for Worker to consume event from Kafka and transition status to READY..."
    $csvProcessed = $null
    $waitCsv = 0
    while ($waitCsv -lt 30) {
        Start-Sleep -Seconds 1
        $waitCsv += 1
        $verCheck = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions"
        $targetVer = $verCheck | Where-Object { $_.id -eq $csvVersionId }
        if ($targetVer -and $targetVer.status -eq "READY") {
            $csvProcessed = $targetVer
            break
        }
        Write-Host "  checking status... currently: $($targetVer.status) (${waitCsv}s)"
    }

    # 5. Confirm worker consumed event, ran inference, and status transitioned to READY
    Assert-Check "3.4: Worker consumed event & status transitioned to READY" ($csvProcessed -and $csvProcessed.status -eq "READY") "Status was $($csvProcessed.status)"
    Assert-Check "3.5: Row count persisted as 3" ($csvProcessed.rowCount -eq 3) "RowCount was $($csvProcessed.rowCount)"
    Assert-Check "3.6: Schema ID populated" ($csvProcessed.schemaId -ne $null) "SchemaId was null"

    # 6. Retrieve schema and preview through REST API
    $csvSchema = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions/$csvVersionId/schema"
    Assert-Check "3.7: Schema retrieved via REST API (5 columns)" ($csvSchema.columns.Count -eq 5) "Columns count was $($csvSchema.columns.Count)"

    $colTypes = @{}
    foreach ($col in $csvSchema.columns) { $colTypes[$col.name] = $col.dataType }
    Assert-Check "3.8: Schema column types inferred accurately" (
        $colTypes["id"] -eq "INTEGER" -and `
        $colTypes["username"] -eq "STRING" -and `
        $colTypes["score"] -eq "DOUBLE" -and `
        $colTypes["is_verified"] -eq "BOOLEAN" -and `
        $colTypes["registered_at"] -eq "TIMESTAMP"
    ) "Types were: id=$($colTypes['id']), username=$($colTypes['username']), score=$($colTypes['score']), is_verified=$($colTypes['is_verified']), registered_at=$($colTypes['registered_at'])"

    $csvPreview = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions/$csvVersionId/preview"
    Assert-Check "3.9: Tabular preview returns 3 rows" ($csvPreview.rows.Count -eq 3) "Rows count was $($csvPreview.rows.Count)"

    # 7. Retrieve data quality recommendations
    $csvRecs = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions/$csvVersionId/recommendations"
    $csvRecsList = @($csvRecs | Where-Object { $null -ne $_ })
    Assert-Check "3.10: Data quality recommendations retrieved" ($csvRecsList.Count -gt 0 -and $null -ne $csvRecsList[0].ruleType) "Rules count was 0"

    # =========================================================================
    # STEP 3B: End-to-End JSON Processing
    # =========================================================================
    Write-Host "`n=== STEP 3B: End-to-End JSON Processing ==="

    $jsonData = @"
[
  {"sku": "SKU-001", "quantity": 15, "unit_price": 49.99, "in_stock": true},
  {"sku": "SKU-002", "quantity": 0, "unit_price": 12.50, "in_stock": false},
  {"sku": "SKU-003", "quantity": 42, "unit_price": 199.00, "in_stock": true},
  {"sku": "SKU-004", "quantity": 8, "unit_price": 75.25, "in_stock": true}
]
"@
    $jsonFile = Join-Path $workspaceRoot "testing\step3_test.json"
    [System.IO.File]::WriteAllText($jsonFile, $jsonData, [System.Text.Encoding]::UTF8)

    $asyncJsonResp = & curl.exe -s -X POST "$baseUri/api/v1/datasets/$datasetId/versions" `
        -H "X-Processing-Mode: async" `
        -H "X-Correlation-ID: corr-step3-json" `
        -H "X-Trace-ID: trace-step3-json" `
        -F "file=@$jsonFile"
    $jsonVer = $asyncJsonResp | ConvertFrom-Json
    $jsonVersionId = $jsonVer.id

    Assert-Check "3.11: Async JSON upload initially returns status UPLOADED" ($jsonVer.status -eq "UPLOADED") "Status was $($jsonVer.status)"

    Write-Host "Waiting up to 30s for Worker to process JSON dataset to READY..."
    $jsonProcessed = $null
    $waitJson = 0
    while ($waitJson -lt 30) {
        Start-Sleep -Seconds 1
        $waitJson += 1
        $verCheck = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions"
        $targetVer = $verCheck | Where-Object { $_.id -eq $jsonVersionId }
        if ($targetVer -and $targetVer.status -eq "READY") {
            $jsonProcessed = $targetVer
            break
        }
    }

    Assert-Check "3.12: Worker consumed JSON event & status transitioned to READY" ($jsonProcessed -and $jsonProcessed.status -eq "READY") "Status was $($jsonProcessed.status)"
    Assert-Check "3.13: JSON dataset row count persisted as 4" ($jsonProcessed.rowCount -eq 4) "RowCount was $($jsonProcessed.rowCount)"

    $jsonPreview = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions/$jsonVersionId/preview"
    Assert-Check "3.14: JSON tabular preview returns 4 rows" ($jsonPreview.rows.Count -eq 4) "Rows count was $($jsonPreview.rows.Count)"

    $jsonRecs = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions/$jsonVersionId/recommendations"
    $jsonRecsList = @($jsonRecs | Where-Object { $null -ne $_ })
    Assert-Check "3.15: JSON data quality recommendations retrieved" ($jsonRecsList.Count -gt 0 -and $null -ne $jsonRecsList[0].ruleType) "Rules count was 0"

} finally {
    Remove-Item (Join-Path $workspaceRoot "testing\step3_test.csv") -Force -ErrorAction SilentlyContinue
    Remove-Item (Join-Path $workspaceRoot "testing\step3_test.json") -Force -ErrorAction SilentlyContinue
}

Write-Host "`n================================================================="
Write-Host "                STEP 3 VALIDATION SUMMARY                        "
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
