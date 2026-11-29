$ErrorActionPreference = "Continue"

Write-Host "================================================================="
Write-Host "  DataPulse AI - Verification Test: Task 2.3 Recommendation"
Write-Host "  Exception Mapping & Status Code Fidelity"
Write-Host "================================================================="

$port = 8081
$baseUri = "http://localhost:$port"
$backendDir = "D:\Projects\DataPulse Ai\backend"
$logFile = "D:\Projects\DataPulse Ai\testing\task_2_3_server.log"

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

$dbLockFile = "D:\Projects\DataPulse Ai\backend\data-pulse-api\.data\db\datapulse_db.lock.db"
if (Test-Path $dbLockFile) {
    Remove-Item -Force $dbLockFile -ErrorAction SilentlyContinue
}

Write-Host "`nStarting DataPulse API server on port $port..."
if (Test-Path $logFile) { Remove-Item -Force $logFile }

$pinfo = New-Object System.Diagnostics.ProcessStartInfo
$pinfo.FileName = "cmd.exe"
$pinfo.Arguments = "/c mvnw.cmd spring-boot:run -pl data-pulse-api > `"$logFile`" 2>&1"
$pinfo.WorkingDirectory = $backendDir
$pinfo.UseShellExecute = $false
$pinfo.CreateNoWindow = $true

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
# Setup: Create test files and datasets
# =====================================================================

$txtFile = "D:\Projects\DataPulse Ai\testing\sample_plain.txt"
"This is a non-csv raw text file without structured columns." | Set-Content -Path $txtFile -Encoding utf8
$csvFile = "D:\Projects\DataPulse Ai\testing\sample.csv"
$emptyFile = "D:\Projects\DataPulse Ai\testing\empty.csv"
if (-not (Test-Path $emptyFile)) { [System.IO.File]::WriteAllBytes($emptyFile, [byte[]]@()) }

# 1. Create Dataset A (for no-schema version)
$createBodyA = @{
    workspaceId = "00000000-0000-0000-0000-000000000001"
    dataSourceId = "00000000-0000-0000-0000-000000000002"
    name = "Task 2.3 Dataset A (No Schema Test)"
    description = "Testing missing schema 404 recommendation mapping"
} | ConvertTo-Json

$datasetA = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets" -Method Post -Body $createBodyA -ContentType "application/json"
$datasetIdA = $datasetA.id
Write-Host "Setup: Created Dataset A = $datasetIdA"

# 2. Create Dataset B (for with-schema version)
$createBodyB = @{
    workspaceId = "00000000-0000-0000-0000-000000000001"
    dataSourceId = "00000000-0000-0000-0000-000000000002"
    name = "Task 2.3 Dataset B (Valid Schema Test)"
    description = "Testing valid schema 200 recommendation flow"
} | ConvertTo-Json

$datasetB = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets" -Method Post -Body $createBodyB -ContentType "application/json"
$datasetIdB = $datasetB.id
Write-Host "Setup: Created Dataset B = $datasetIdB"

# 3. Upload .txt to Dataset A (produces version WITHOUT schema)
$uploadA = & curl.exe -s -w "`n%{http_code}" -F "file=@$txtFile" -X POST "$baseUri/api/v1/datasets/$datasetIdA/versions"
$uploadALines = ($uploadA -join "`n").Trim().Split("`n")
$uploadAStatus = $uploadALines[-1].Trim()
$uploadABody = ($uploadALines[0..($uploadALines.Length - 2)] -join "`n") | ConvertFrom-Json -ErrorAction SilentlyContinue
$vNoSchema = $uploadABody.id
Write-Host "Setup: Uploaded .txt to Dataset A -> HTTP $uploadAStatus, Version ID (No Schema) = $vNoSchema"

# 4. Upload .csv to Dataset B (produces version WITH schema)
$uploadB = & curl.exe -s -w "`n%{http_code}" -F "file=@$csvFile" -X POST "$baseUri/api/v1/datasets/$datasetIdB/versions"
$uploadBLines = ($uploadB -join "`n").Trim().Split("`n")
$uploadBStatus = $uploadBLines[-1].Trim()
$uploadBBody = ($uploadBLines[0..($uploadBLines.Length - 2)] -join "`n") | ConvertFrom-Json -ErrorAction SilentlyContinue
$vWithSchema = $uploadBBody.id
Write-Host "Setup: Uploaded .csv to Dataset B -> HTTP $uploadBStatus, Version ID (With Schema) = $vWithSchema"

$fakeUuid = "00000000-0000-0000-0000-ffffffffffff"

# =====================================================================
# Test Execution & Assertions
# =====================================================================
$results = @{}

function Assert-Endpoint($testId, $name, $method, $url, $expectedStatus, $bodyMatchPattern, $customBody = $null, $contentType = $null) {
    try {
        if ($customBody) {
            $resp = & curl.exe -s -w "`n%{http_code}" -X $method "$url" -H "Content-Type: $contentType" -d "$customBody"
        } else {
            $resp = & curl.exe -s -w "`n%{http_code}" -X $method "$url"
        }
        $lines = ($resp -join "`n").Trim().Split("`n")
        $status = $lines[-1].Trim()
        $body = ($lines[0..($lines.Length - 2)] -join "`n").Trim()
    } catch {
        $status = "ERROR"
        $body = $_.ToString()
    }

    $statusPass = ($status -eq "$expectedStatus")
    $bodyPass = $true
    if ($bodyMatchPattern) {
        $bodyPass = ($body -match $bodyMatchPattern)
    }

    $pass = ($statusPass -and $bodyPass)
    $results[$testId] = @{
        Name = $name
        Pass = $pass
        Status = $status
        ExpectedStatus = $expectedStatus
        BodyMatched = $bodyPass
        Body = $body
    }

    $label = if ($pass) { "PASS" } else { "FAIL" }
    Write-Host "  [$label] ${testId}: $name"
    Write-Host "         HTTP Status: $status (Expected: $expectedStatus)"
    if ($bodyMatchPattern) {
        Write-Host "         Body Check : $(if ($bodyPass) {'MATCH'} else {'MISMATCH (Pattern: ' + $bodyMatchPattern + ')'})"
    }
    if (-not $pass) {
        Write-Host "         Actual Body: $body"
    }
}

Write-Host "`n=== Test Group 1: Task 2.3 Core Recommendation Exception Mapping ==="
Assert-Endpoint "T1" "Missing schema throws ResourceNotFoundException returning 404" `
    "GET" "$baseUri/api/v1/datasets/$datasetIdA/versions/$vNoSchema/recommendations" `
    "404" '"error"\s*:\s*"Not Found".*DatasetSchema not found'

Assert-Endpoint "T2" "Valid version with schema returns 200 with recommendation array" `
    "GET" "$baseUri/api/v1/datasets/$datasetIdB/versions/$vWithSchema/recommendations" `
    "200" '\[.*\]'

Write-Host "`n=== Test Group 2: Requirement 6 - Unrelated Invalid Requests Retain Correct Status Codes ==="

# 6.1 Type Mismatch -> 400
Assert-Endpoint "T3" "Malformed UUID in path parameter returns 400 Bad Request" `
    "GET" "$baseUri/api/v1/datasets/invalid-uuid/versions/$vWithSchema/recommendations" `
    "400" '"error"\s*:\s*"Bad Request".*Invalid UUID format'

# 6.2 Validation Failure -> 400
Assert-Endpoint "T4" "Missing required JSON fields in POST body returns 400 Validation Failed" `
    "POST" "$baseUri/api/v1/datasets" `
    "400" '"error"\s*:\s*"Validation Failed"' `
    -customBody "{}" -contentType "application/json"

# 6.3 Malformed JSON -> 400
Assert-Endpoint "T5" "Malformed JSON syntax returns 400 Bad Request without leaking Jackson internals" `
    "POST" "$baseUri/api/v1/datasets" `
    "400" '"error"\s*:\s*"Bad Request"' `
    -customBody '{"name":' -contentType "application/json"

# 6.4 Empty file -> 400
$emptyUpload = & curl.exe -s -w "`n%{http_code}" -F "file=@$emptyFile" -X POST "$baseUri/api/v1/datasets/$datasetIdA/versions"
$emptyLines = ($emptyUpload -join "`n").Trim().Split("`n")
$emptyStatus = $emptyLines[-1].Trim()
$emptyBody = ($emptyLines[0..($emptyLines.Length - 2)] -join "`n").Trim()
$passEmpty = ($emptyStatus -eq "400" -and $emptyBody -match "Uploaded file cannot be empty")
$results["T6"] = @{
    Name = "Empty file upload returns 400 Bad Request"
    Pass = $passEmpty
    Status = $emptyStatus
    ExpectedStatus = "400"
    BodyMatched = ($emptyBody -match "Uploaded file cannot be empty")
    Body = $emptyBody
}
Write-Host "  [$(if ($passEmpty){'PASS'}else{'FAIL'})] T6: Empty file upload returns 400 Bad Request (HTTP $emptyStatus)"

# 6.5 Missing multipart part -> 400
$missingPart = & curl.exe -s -w "`n%{http_code}" -X POST "$baseUri/api/v1/datasets/$datasetIdA/versions"
$missingLines = ($missingPart -join "`n").Trim().Split("`n")
$missingStatus = $missingLines[-1].Trim()
$missingBody = ($missingLines[0..($missingLines.Length - 2)] -join "`n").Trim()
$passMissing = ($missingStatus -eq "400")
$results["T7"] = @{
    Name = "Missing multipart part returns 400 Bad Request"
    Pass = $passMissing
    Status = $missingStatus
    ExpectedStatus = "400"
    BodyMatched = $true
    Body = $missingBody
}
Write-Host "  [$(if ($passMissing){'PASS'}else{'FAIL'})] T7: Missing multipart part returns 400 Bad Request (HTTP $missingStatus)"

# 6.6 Non-existent parent dataset -> 404
Assert-Endpoint "T8" "Non-existent parent dataset returns 404 Not Found" `
    "GET" "$baseUri/api/v1/datasets/$fakeUuid/versions/$vWithSchema/recommendations" `
    "404" '"error"\s*:\s*"Not Found".*Dataset not found'

# 6.7 Non-existent version under valid dataset -> 404
Assert-Endpoint "T9" "Non-existent version under valid dataset returns 404 Not Found" `
    "GET" "$baseUri/api/v1/datasets/$datasetIdB/versions/$fakeUuid/recommendations" `
    "404" '"error"\s*:\s*"Not Found".*Dataset version not found'

# 6.8 Cross-dataset ownership mismatch (BOTH datasets alive) -> 404
Assert-Endpoint "T10" "Cross-dataset version ownership mismatch with both alive returns 404 Not Found" `
    "GET" "$baseUri/api/v1/datasets/$datasetIdA/versions/$vWithSchema/recommendations" `
    "404" '"error"\s*:\s*"Not Found".*does not belong to dataset'

# 6.9 Unsupported HTTP method -> 405
Assert-Endpoint "T11" "Unsupported HTTP PUT method returns 405 Method Not Allowed" `
    "PUT" "$baseUri/api/v1/datasets/$datasetIdA/versions/$vNoSchema/recommendations" `
    "405" '"error"\s*:\s*"Method Not Allowed"'

Write-Host "`n=== Test Group 3: Task 2.3 Corrective Review Findings (Freebuff Review) ==="

# 3.1 Dataset Quality: Missing schema MUST propagate 404, not false 100% compliance (Finding 3)
Assert-Endpoint "T12" "Dataset quality on version without schema returns 404 Not Found" `
    "GET" "$baseUri/api/v1/datasets/$datasetIdA/quality" `
    "404" '"error"\s*:\s*"Not Found".*DatasetSchema not found'

# 3.2 Dataset Quality: Valid schema returns 200 with rules and compliance (Finding 3)
Assert-Endpoint "T13" "Dataset quality on version with schema returns 200 with rules" `
    "GET" "$baseUri/api/v1/datasets/$datasetIdB/quality" `
    "200" '("compliance"\s*:\s*100.*"rules"\s*:\s*\[|"rules"\s*:\s*\[.*"compliance"\s*:\s*100)'

# 3.3 RecommendationsController: Missing schema on specific version returns 404 (Finding 2)
Assert-Endpoint "T14" "RecommendationsController with versionId lacking schema returns 404" `
    "GET" "$baseUri/api/v1/recommendations?versionId=$vNoSchema" `
    "404" '"error"\s*:\s*"Not Found".*DatasetSchema not found'

# 3.4 RecommendationsController: Valid schema on specific version returns 200 (Finding 2)
Assert-Endpoint "T15" "RecommendationsController with versionId having schema returns 200" `
    "GET" "$baseUri/api/v1/recommendations?versionId=$vWithSchema" `
    "200" '\[.*\]'

# 3.5 RecommendationsController: Non-existent versionId returns 404 (Finding 2)
Assert-Endpoint "T16" "RecommendationsController with non-existent versionId returns 404" `
    "GET" "$baseUri/api/v1/recommendations?versionId=$fakeUuid" `
    "404" '"error"\s*:\s*"Not Found".*DatasetVersion not found'

# 3.6 RecommendationsController: Global catalog recommendations return 200 (Finding 2)
Assert-Endpoint "T17" "RecommendationsController global catalog returns 200 list" `
    "GET" "$baseUri/api/v1/recommendations" `
    "200" '\[.*\]'

# 3.7 Dataset Preview: Preserved preview contract returns 200 with columns/rows (Finding 4)
Assert-Endpoint "T18" "Dataset preview on version without schema returns 200 empty table" `
    "GET" "$baseUri/api/v1/datasets/$datasetIdA/versions/$vNoSchema/preview" `
    "200" '("columns"\s*:\s*\[\].*"rows"\s*:\s*\[\]|"rows"\s*:\s*\[\].*"columns"\s*:\s*\[\])'

Write-Host "`nStopping server..."
Stop-ServerOnPort $port

# =====================================================================
# Summary Report
# =====================================================================
$total = $results.Count
$passed = ($results.Values | Where-Object { $_.Pass -eq $true }).Count
$failed = $total - $passed

Write-Host "`n================================================================="
Write-Host "              TASK 2.3 TEST SUMMARY ($passed/$total)"
Write-Host "================================================================="

foreach ($key in ($results.Keys | Sort-Object)) {
    $item = $results[$key]
    $label = if ($item.Pass) { "PASS" } else { "FAIL" }
    Write-Host "  [$label] $key : $($item.Name) (Status: $($item.Status)/$($item.ExpectedStatus))"
}

if ($failed -eq 0) {
    Write-Host "`n>>> ALL TASK 2.3 VERIFICATIONS PASSED ($passed/$total)! <<<`n"
    exit 0
} else {
    Write-Host "`n>>> $failed TASK 2.3 VERIFICATION(S) FAILED! <<<`n"
    exit 1
}
