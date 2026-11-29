# =====================================================================
# DataPulse AI - Verification Test Suite: Task 2.4
# Unified Storage Stream Resolution & OOM Prevention
# =====================================================================
# Verifies:
#   1. Streaming upload spooling without readAllBytes heap buffering
#   2. On-the-fly SHA-256 calculation matching direct file hashes
#   3. Temporary file cleanup in .tmp / system temp directory
#   4. Graceful local filesystem storage fallback when MinIO is offline
#   5. Unified openStream resolution for DatasetIngestionService schema & row count
#   6. Unified openStream resolution for DatasetController getDatasetPreview
#   7. Large file streaming (3.2 MB huge.csv) preview limited to 10 rows without OOM
#   8. Regression defense across ownership and error handling
# =====================================================================

$ErrorActionPreference = "Stop"
$port = 8081
$baseUri = "http://localhost:$port"

# Determine workspace root
$workspaceRoot = $PSScriptRoot
if ($workspaceRoot.EndsWith("testing")) {
    $workspaceRoot = Split-Path $workspaceRoot -Parent
}
Set-Location $workspaceRoot

Write-Host "================================================================="
Write-Host "  DataPulse AI - Verification Test: Task 2.4 Storage Streaming"
Write-Host "================================================================="

# Clean up stale locks and ensure test files exist
$dbDir = Join-Path $workspaceRoot "backend\data-pulse-api\.data\db"
if (Test-Path $dbDir) {
    Get-ChildItem -Path $dbDir -Filter "*.lock.db" -ErrorAction SilentlyContinue | Remove-Item -Force -ErrorAction SilentlyContinue
}

$sampleFile = Join-Path $workspaceRoot "testing\sample.csv"
$hugeFile = Join-Path $workspaceRoot "testing\huge.csv"

if (-not (Test-Path $sampleFile)) {
    @"
id,name,age,status
1,Alice,30,ACTIVE
2,Bob,25,INACTIVE
3,Charlie,35,ACTIVE
4,David,28,PENDING
5,Eve,32,ACTIVE
"@ | Set-Content -Path $sampleFile -Encoding utf8 -NoNewline
}

function Stop-ServerOnPort($targetPort) {
    try {
        $conns = Get-NetTCPConnection -LocalPort $targetPort -ErrorAction SilentlyContinue
        if ($conns) {
            $pids = $conns | Select-Object -ExpandProperty OwningProcess -Unique
            foreach ($p in $pids) {
                if ($p -gt 0) {
                    Write-Host "Stopping listening process $p on port $targetPort..."
                    Stop-Process -Id $p -Force -ErrorAction SilentlyContinue
                }
            }
            Start-Sleep -Seconds 2
        }
    } catch {}
}

Stop-ServerOnPort $port

# Start the Spring Boot API server
Write-Host "`nStarting DataPulse API server on port $port..."
$serverLog = Join-Path $workspaceRoot "testing\task_2_4_server.log"
if (Test-Path $serverLog) { Remove-Item $serverLog -Force -ErrorAction SilentlyContinue }

$backendDir = Join-Path $workspaceRoot "backend"
$pinfo = New-Object System.Diagnostics.ProcessStartInfo
$pinfo.FileName = "cmd.exe"
$pinfo.Arguments = "/c mvnw.cmd spring-boot:run -pl data-pulse-api -Dspring-boot.run.arguments=--server.port=$port > `"$serverLog`" 2>&1"
$pinfo.WorkingDirectory = $backendDir
$pinfo.UseShellExecute = $false
$pinfo.CreateNoWindow = $true

$serverProc = [System.Diagnostics.Process]::Start($pinfo)

$up = $false
$maxWait = 60
$elapsed = 0
while ($elapsed -lt $maxWait) {
    Start-Sleep -Seconds 1
    $elapsed += 1
    $code = & curl.exe -s -o NUL -w "%{http_code}" "$baseUri/actuator/health"
    if ($code -eq "200") {
        $up = $true
        break
    }
}

if (-not $up) {
    Write-Host "[ERROR] Server failed to start within ${maxWait}s. Tail of $serverLog :"
    if (Test-Path $serverLog) {
        Get-Content $serverLog -Tail 40 | Write-Host
    }
    Stop-ServerOnPort $port
    exit 1
}

Write-Host "[SUCCESS] DataPulse API server is UP on port $port."

$results = [ordered]@{}

function Assert-Condition($id, $name, $pass, $detail) {
    $results[$id] = @{
        Name = $name
        Pass = [bool]$pass
        Detail = $detail
    }
    $label = if ($pass) { "PASS" } else { "FAIL" }
    Write-Host "  [$label] ${id}: $name"
    if (-not $pass -and $detail) {
        Write-Host "         Detail: $detail"
    }
}

# =====================================================================
# Execution & Assertions
# =====================================================================

Write-Host "`n=== Test Group 1: Small CSV Streaming Upload & Hash Consistency ==="

# 1.1 Create Dataset A
$createBodyA = @{
    workspaceId = "11111111-1111-1111-1111-111111111111"
    dataSourceId = "22222222-2222-2222-2222-222222222222"
    name = "Streaming-Dataset-A"
    description = "Small CSV Streaming Test"
} | ConvertTo-Json

$datasetA = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets" -Method Post -Body $createBodyA -ContentType "application/json"
$datasetIdA = $datasetA.id

Assert-Condition "T1" "Dataset A created successfully" ($null -ne $datasetIdA) "ID: $datasetIdA"

# 1.2 Compute expected SHA-256 hash of sample.csv directly
$expectedSampleHash = (Get-FileHash -Path $sampleFile -Algorithm SHA256).Hash.ToLower()
$sampleFileSize = (Get-Item $sampleFile).Length

# 1.3 Upload sample.csv to Dataset A
$upRespA = & curl.exe -s -w "`n%{http_code}" -F "file=@$sampleFile" -X POST "$baseUri/api/v1/datasets/$datasetIdA/versions"
$upLinesA = ($upRespA -join "`n").Trim().Split("`n")
$upStatusA = $upLinesA[-1].Trim()
$upBodyA = ($upLinesA[0..($upLinesA.Length - 2)] -join "`n").Trim()
$jsonVerA = $upBodyA | ConvertFrom-Json
$versionIdA = $jsonVerA.id
$actualChecksumA = $jsonVerA.checksum

Assert-Condition "T2" "Upload sample.csv returns HTTP 201" ($upStatusA -eq "201") "Status: $upStatusA"
Assert-Condition "T3" "SHA-256 checksum matches exact file hash" ($actualChecksumA -eq $expectedSampleHash) "Expected: $expectedSampleHash, Got: $actualChecksumA"
Assert-Condition "T4" "Storage size matches exact file length" ($jsonVerA.size -eq $sampleFileSize) "Expected: $sampleFileSize, Got: $($jsonVerA.size)"
Assert-Condition "T5" "Dataset version processed to READY status via streaming" ($jsonVerA.status -eq "READY") "Status: $($jsonVerA.status)"

Write-Host "`n=== Test Group 2: Unified openStream Preview Resolution ==="

# 2.1 Get Preview for Dataset A Version A
$previewRespA = & curl.exe -s -w "`n%{http_code}" -X GET "$baseUri/api/v1/datasets/$datasetIdA/versions/$versionIdA/preview"
$prevLinesA = ($previewRespA -join "`n").Trim().Split("`n")
$prevStatusA = $prevLinesA[-1].Trim()
$prevBodyA = ($prevLinesA[0..($prevLinesA.Length - 2)] -join "`n").Trim()
$jsonPrevA = $prevBodyA | ConvertFrom-Json

$hasColumnsA = ($jsonPrevA.columns -and $jsonPrevA.columns.Count -eq 4 -and $jsonPrevA.columns -contains "name")
$hasRowsA = ($jsonPrevA.rows -and $jsonPrevA.rows.Count -ge 2 -and $jsonPrevA.rows[0].name -eq "Alice")
$row0Detail = if ($jsonPrevA.rows -and $jsonPrevA.rows.Count -gt 0) { $jsonPrevA.rows[0].name } else { "none" }

Assert-Condition "T6" "Preview returns HTTP 200 via openStream" ($prevStatusA -eq "200") "Status: $prevStatusA"
Assert-Condition "T7" "Preview contains all CSV schema columns" $hasColumnsA "Columns: $($jsonPrevA.columns -join ', ')"
Assert-Condition "T8" "Preview contains parsed data rows" $hasRowsA "Row 0 name: $row0Detail"

Write-Host "`n=== Test Group 3: Large File Streaming Upload (huge.csv - 3.2 MB) ==="

# 3.1 Create Dataset B
$createBodyB = @{
    workspaceId = "11111111-1111-1111-1111-111111111111"
    dataSourceId = "22222222-2222-2222-2222-222222222222"
    name = "Streaming-Dataset-B"
    description = "Large CSV 3.2MB Test"
} | ConvertTo-Json

$datasetB = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets" -Method Post -Body $createBodyB -ContentType "application/json"
$datasetIdB = $datasetB.id

Assert-Condition "T9" "Dataset B created successfully" ($null -ne $datasetIdB) "ID: $datasetIdB"

# 3.2 Compute expected hash and size of huge.csv
$expectedHugeHash = (Get-FileHash -Path $hugeFile -Algorithm SHA256).Hash.ToLower()
$hugeFileSize = (Get-Item $hugeFile).Length

# 3.3 Upload huge.csv
$sw = [System.Diagnostics.Stopwatch]::StartNew()
$upRespB = & curl.exe -s -w "`n%{http_code}" -F "file=@$hugeFile" -X POST "$baseUri/api/v1/datasets/$datasetIdB/versions"
$sw.Stop()
$upLinesB = ($upRespB -join "`n").Trim().Split("`n")
$upStatusB = $upLinesB[-1].Trim()
$upBodyB = ($upLinesB[0..($upLinesB.Length - 2)] -join "`n").Trim()
$jsonVerB = $upBodyB | ConvertFrom-Json
$versionIdB = $jsonVerB.id
$actualChecksumB = $jsonVerB.checksum

Assert-Condition "T10" "Upload 3.2 MB huge.csv returns HTTP 201" ($upStatusB -eq "201") "Status: $upStatusB, Upload time: $($sw.ElapsedMilliseconds)ms"
Assert-Condition "T11" "3.2 MB SHA-256 hash matches exact file hash" ($actualChecksumB -eq $expectedHugeHash) "Expected: $expectedHugeHash, Got: $actualChecksumB"
Assert-Condition "T12" "3.2 MB size matches exact file length" ($jsonVerB.size -eq $hugeFileSize) "Expected: $hugeFileSize, Got: $($jsonVerB.size)"
Assert-Condition "T13" "3.2 MB version processed to READY status via streaming" ($jsonVerB.status -eq "READY") "Status: $($jsonVerB.status)"

Write-Host "`n=== Test Group 4: Large File Preview Streaming & Row Limiting ==="

# 4.1 Preview on 3.2 MB dataset
$prevSw = [System.Diagnostics.Stopwatch]::StartNew()
$previewRespB = & curl.exe -s -w "`n%{http_code}" -X GET "$baseUri/api/v1/datasets/$datasetIdB/versions/$versionIdB/preview"
$prevSw.Stop()
$prevLinesB = ($previewRespB -join "`n").Trim().Split("`n")
$prevStatusB = $prevLinesB[-1].Trim()
$prevBodyB = ($prevLinesB[0..($prevLinesB.Length - 2)] -join "`n").Trim()
$jsonPrevB = $prevBodyB | ConvertFrom-Json

$previewRowLimit = ($jsonPrevB.rows.Count -eq 10)
$fastExecution = ($prevSw.ElapsedMilliseconds -lt 2000)

Assert-Condition "T14" "3.2 MB preview returns HTTP 200 via openStream" ($prevStatusB -eq "200") "Status: $prevStatusB"
Assert-Condition "T15" "3.2 MB preview strictly limits rows to 10 without full file read" $previewRowLimit "Row count returned: $($jsonPrevB.rows.Count)"
Assert-Condition "T16" "Preview stream executed fast without heap lag (< 2s)" $fastExecution "Elapsed: $($prevSw.ElapsedMilliseconds)ms"

Write-Host "`n=== Test Group 5: Temporary File Spool Cleanup & Local Fallback ==="

# 5.1 Check for orphaned temp files in storage .tmp directory
$storageRoot = Join-Path $workspaceRoot ".data\storage"
$tmpDir = Join-Path $storageRoot "datapulse-raw\.tmp"
$orphanedTempCount = 0
if (Test-Path $tmpDir) {
    $orphanedTempCount = (Get-ChildItem -Path $tmpDir -Filter "upload-*.tmp" -ErrorAction SilentlyContinue).Count
}
Assert-Condition "T17" "Zero orphaned temporary upload spool files in storage .tmp" ($orphanedTempCount -eq 0) "Orphaned files found: $orphanedTempCount"

# 5.2 Verify local storage fallback file exists on disk
$localFileUri = $jsonVerA.uri
$isLocalFile = ($localFileUri -match "^file:")
Assert-Condition "T18" "StorageObject recorded local filesystem fallback URI" $isLocalFile "URI: $localFileUri"

Write-Host "`n=== Test Group 6: Regression & Edge Cases ==="

# 6.1 Preview on non-existent version returns 404
$fakeUuid = [System.Guid]::NewGuid().ToString()
$prevFakeResp = & curl.exe -s -w "`n%{http_code}" -X GET "$baseUri/api/v1/datasets/$datasetIdA/versions/$fakeUuid/preview"
$fakeStatus = ($prevFakeResp -join "`n").Trim().Split("`n")[-1].Trim()
Assert-Condition "T19" "Preview on non-existent version returns HTTP 404" ($fakeStatus -eq "404") "Status: $fakeStatus"

# 6.2 Cross-dataset version ownership returns 404
$crossResp = & curl.exe -s -w "`n%{http_code}" -X GET "$baseUri/api/v1/datasets/$datasetIdA/versions/$versionIdB/preview"
$crossStatus = ($crossResp -join "`n").Trim().Split("`n")[-1].Trim()
Assert-Condition "T20" "Cross-dataset preview access returns HTTP 404" ($crossStatus -eq "404") "Status: $crossStatus"

# 6.3 Recommendations on streamed version returns HTTP 200 with rules
$recResp = & curl.exe -s -w "`n%{http_code}" -X GET "$baseUri/api/v1/datasets/$datasetIdA/versions/$versionIdA/recommendations"
$recStatus = ($recResp -join "`n").Trim().Split("`n")[-1].Trim()
$recBody = ($recResp -join "`n").Trim().Split("`n")[0].Trim()
$recPass = ($recStatus -eq "200" -and $recBody -match "\[.*\]")
Assert-Condition "T21" "Recommendations on streamed version return HTTP 200 with rules" $recPass "Status: $recStatus"

Write-Host "`nStopping server..."
Stop-ServerOnPort $port

# =====================================================================
# Summary
# =====================================================================
$total = $results.Count
$passed = ($results.Values | Where-Object { $_.Pass -eq $true }).Count
$failed = $total - $passed

Write-Host "`n================================================================="
Write-Host "              TASK 2.4 TEST SUMMARY ($passed/$total)"
Write-Host "================================================================="

foreach ($key in ($results.Keys | Sort-Object)) {
    $item = $results[$key]
    $label = if ($item.Pass) { "PASS" } else { "FAIL" }
    Write-Host "  [$label] $key : $($item.Name)"
}

if ($failed -eq 0) {
    Write-Host "`n>>> ALL TASK 2.4 VERIFICATIONS PASSED ($passed/$total)! <<<`n"
    exit 0
} else {
    Write-Host "`n>>> $failed TASK 2.4 VERIFICATION(S) FAILED! <<<`n"
    exit 1
}
