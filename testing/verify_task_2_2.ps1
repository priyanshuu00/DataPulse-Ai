$ErrorActionPreference = "Continue"

Write-Host "================================================================="
Write-Host "  DataPulse AI - Verification Test: Task 2.2 Version Access"
Write-Host "  & Ownership Validation"
Write-Host "================================================================="

$port = 8081
$baseUri = "http://localhost:$port"
$backendDir = "D:\Projects\DataPulse Ai\backend"
$logFile = "D:\Projects\DataPulse Ai\testing\task_2_2_server.log"

function Stop-ServerOnPort($p) {
    try {
        $netstat = netstat -ano | Select-String ":$p\s" | Where-Object { $_ -match "LISTENING" }
        foreach ($line in $netstat) {
            $parts = ($line -replace '\s+', ' ').Trim().Split(' ')
            $pidToKill = $parts[-1]
            if ($pidToKill -and $pidToKill -ne "0") {
                Write-Host "Stopping listening process $pidToKill on port $p..."
                cmd.exe /c "taskkill /F /T /PID $pidToKill >nul 2>&1"
            }
        }
    } catch {}
    for ($i = 0; $i -lt 5; $i++) {
        $listening = netstat -ano | Select-String ":$p\s" | Where-Object { $_ -match "LISTENING" }
        if (-not $listening) { break }
        Start-Sleep -Seconds 1
    }
}

Stop-ServerOnPort $port

Write-Host "`nStarting DataPulse API server on port $port..."
if (Test-Path $logFile) { Remove-Item -Force $logFile }

$pinfo = New-Object System.Diagnostics.ProcessStartInfo
$pinfo.FileName = "cmd.exe"
$pinfo.Arguments = "/c mvnw.cmd spring-boot:run -pl data-pulse-api > `"$logFile`" 2>&1"
$pinfo.WorkingDirectory = $backendDir
$pinfo.UseShellExecute = $false
$pinfo.CreateNoWindow = $true

$env:SERVER_PORT = "$port"
$serverProc = [System.Diagnostics.Process]::Start($pinfo)

$ready = $false
for ($i = 0; $i -lt 60; $i++) {
    Start-Sleep -Seconds 1
    try {
        $resp = Invoke-WebRequest -Uri "$baseUri/actuator/health" -UseBasicParsing -TimeoutSec 2 -ErrorAction SilentlyContinue
        if ($resp.StatusCode -eq 200) {
            $ready = $true
            break
        }
    } catch {}
}

if (-not $ready) {
    Write-Host "[ERROR] Server failed to start within 60s. Tail of $logFile :"
    if (Test-Path $logFile) { Get-Content $logFile -Tail 30 }
    Stop-ServerOnPort $port
    exit 1
}

Write-Host "[SUCCESS] DataPulse API server is UP on port $port.`n"

# =====================================================================
# Setup: Create two datasets and upload a file to each
# =====================================================================

$createBodyA = @{
    workspaceId = "00000000-0000-0000-0000-000000000001"
    dataSourceId = "00000000-0000-0000-0000-000000000002"
    name = "Task 2.2 Dataset A"
    description = "Ownership validation test - Dataset A"
} | ConvertTo-Json

$createBodyB = @{
    workspaceId = "00000000-0000-0000-0000-000000000001"
    dataSourceId = "00000000-0000-0000-0000-000000000002"
    name = "Task 2.2 Dataset B"
    description = "Ownership validation test - Dataset B"
} | ConvertTo-Json

$datasetA = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets" -Method Post -Body $createBodyA -ContentType "application/json"
$datasetIdA = $datasetA.id
Write-Host "Setup: Created Dataset A = $datasetIdA"

$datasetB = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets" -Method Post -Body $createBodyB -ContentType "application/json"
$datasetIdB = $datasetB.id
Write-Host "Setup: Created Dataset B = $datasetIdB"

# Upload a file to Dataset A
$testFile = "D:\Projects\DataPulse Ai\testing\sample.csv"
$uploadA = & curl.exe -s -w "`n%{http_code}" -F "file=@$testFile" -X POST "$baseUri/api/v1/datasets/$datasetIdA/versions"
$uploadALines = ($uploadA -join "`n").Trim().Split("`n")
$uploadAStatus = $uploadALines[-1].Trim()
$uploadABody = ($uploadALines[0..($uploadALines.Length - 2)] -join "`n") | ConvertFrom-Json -ErrorAction SilentlyContinue
$versionIdA = $uploadABody.id
Write-Host "Setup: Uploaded file to Dataset A -> HTTP $uploadAStatus, Version ID = $versionIdA"
if (-not $versionIdA) {
    Write-Host "[ERROR] Upload A failed! Output was:"
    Write-Host ($uploadA -join "`n")
}

# Upload a file to Dataset B
$uploadB = & curl.exe -s -w "`n%{http_code}" -F "file=@$testFile" -X POST "$baseUri/api/v1/datasets/$datasetIdB/versions"
$uploadBLines = ($uploadB -join "`n").Trim().Split("`n")
$uploadBStatus = $uploadBLines[-1].Trim()
$uploadBBody = ($uploadBLines[0..($uploadBLines.Length - 2)] -join "`n") | ConvertFrom-Json -ErrorAction SilentlyContinue
$versionIdB = $uploadBBody.id
Write-Host "Setup: Uploaded file to Dataset B -> HTTP $uploadBStatus, Version ID = $versionIdB"
if (-not $versionIdB) {
    Write-Host "[ERROR] Upload B failed! Output was:"
    Write-Host ($uploadB -join "`n")
}

$fakeDatasetId = "00000000-0000-0000-0000-ffffffffffff"

# =====================================================================
# Test Results Tracking
# =====================================================================
$results = @{}

function Run-Test($name, $method, $url, $expectedStatus) {
    try {
        $resp = & curl.exe -s -w "`n%{http_code}" -X $method "$url"
        $lines = ($resp -join "`n").Trim().Split("`n")
        $status = $lines[-1].Trim()
    } catch {
        $status = "ERROR"
    }
    $pass = ($status -eq "$expectedStatus")
    $results[$name] = $pass
    $label = if ($pass) { "PASS" } else { "FAIL" }
    Write-Host "  [$label] $name : HTTP $status (Expected: $expectedStatus)"
}

Write-Host "`n=== Test Group 1: Deleted/Non-Existent Dataset Returns 404 ===`n"

# Soft-delete Dataset A
$delResp = & curl.exe -s -w "`n%{http_code}" -X DELETE "$baseUri/api/v1/datasets/$datasetIdA"
$delLines = ($delResp -join "`n").Trim().Split("`n")
$delStatus = $delLines[-1].Trim()
Write-Host "  Soft-deleted Dataset A -> HTTP $delStatus"

Run-Test "1a: GET versions of deleted dataset" "GET" "$baseUri/api/v1/datasets/$datasetIdA/versions" "404"
Run-Test "1b: GET specific version of deleted dataset" "GET" "$baseUri/api/v1/datasets/$datasetIdA/versions/$versionIdA" "404"
Run-Test "1c: GET schema of deleted dataset" "GET" "$baseUri/api/v1/datasets/$datasetIdA/schema" "404"
Run-Test "1d: GET preview of deleted dataset" "GET" "$baseUri/api/v1/datasets/$datasetIdA/preview" "404"
Run-Test "1e: GET quality of deleted dataset" "GET" "$baseUri/api/v1/datasets/$datasetIdA/quality" "404"
Run-Test "1f: GET recommendations of deleted dataset" "GET" "$baseUri/api/v1/datasets/$datasetIdA/versions/$versionIdA/recommendations" "404"

Write-Host "`n=== Test Group 2: Non-Existent Dataset ID Returns 404 ===`n"

Run-Test "2a: GET versions of fake dataset" "GET" "$baseUri/api/v1/datasets/$fakeDatasetId/versions" "404"
Run-Test "2b: GET version of fake dataset" "GET" "$baseUri/api/v1/datasets/$fakeDatasetId/versions/$versionIdB" "404"
Run-Test "2c: GET schema of fake dataset" "GET" "$baseUri/api/v1/datasets/$fakeDatasetId/schema" "404"
Run-Test "2d: GET preview of fake dataset" "GET" "$baseUri/api/v1/datasets/$fakeDatasetId/preview" "404"
Run-Test "2e: GET quality of fake dataset" "GET" "$baseUri/api/v1/datasets/$fakeDatasetId/quality" "404"

Write-Host "`n=== Test Group 3: Cross-Dataset Version Ownership Returns 404 ===`n"

Run-Test "3a: GET version B under dataset B (valid)" "GET" "$baseUri/api/v1/datasets/$datasetIdB/versions/$versionIdB" "200"
Run-Test "3b: GET version A under dataset B (cross-ownership)" "GET" "$baseUri/api/v1/datasets/$datasetIdB/versions/$versionIdA" "404"
Run-Test "3c: GET schema version A under dataset B" "GET" "$baseUri/api/v1/datasets/$datasetIdB/versions/$versionIdA/schema" "404"
Run-Test "3d: GET preview version A under dataset B" "GET" "$baseUri/api/v1/datasets/$datasetIdB/versions/$versionIdA/preview" "404"
Run-Test "3e: GET recommendations version A under dataset B" "GET" "$baseUri/api/v1/datasets/$datasetIdB/versions/$versionIdA/recommendations" "404"

Write-Host "`n=== Test Group 4: Valid Dataset Access Still Works (200) ===`n"

Run-Test "4a: GET versions of live dataset B" "GET" "$baseUri/api/v1/datasets/$datasetIdB/versions" "200"
Run-Test "4b: GET specific version B of dataset B" "GET" "$baseUri/api/v1/datasets/$datasetIdB/versions/$versionIdB" "200"
Run-Test "4c: GET schema of live dataset B" "GET" "$baseUri/api/v1/datasets/$datasetIdB/schema" "200"
Run-Test "4d: GET preview of live dataset B" "GET" "$baseUri/api/v1/datasets/$datasetIdB/preview" "200"
Run-Test "4e: GET quality of live dataset B" "GET" "$baseUri/api/v1/datasets/$datasetIdB/quality" "200"

Write-Host "`nStopping server..."
Stop-ServerOnPort $port

# =====================================================================
# Summary
# =====================================================================
$totalTests = $results.Count
$passed = ($results.Values | Where-Object { $_ -eq $true }).Count
$failed = $totalTests - $passed

Write-Host "`n================================================================="
Write-Host "              TASK 2.2 TEST SUMMARY ($passed/$totalTests)"
Write-Host "================================================================="

foreach ($entry in ($results.GetEnumerator() | Sort-Object Name)) {
    $label = if ($entry.Value) { "PASS" } else { "FAIL" }
    Write-Host "  [$label] $($entry.Key)"
}

if ($failed -eq 0) {
    Write-Host "`n>>> ALL TASK 2.2 VERIFICATIONS PASSED SUCCESSFULLY! <<<`n"
    exit 0
} else {
    Write-Host "`n>>> $failed TASK 2.2 VERIFICATION(S) FAILED! <<<`n"
    exit 1
}

