$ErrorActionPreference = "Continue"

Write-Host "================================================================="
Write-Host "  DataPulse AI - Comprehensive Verification Test Suite (R1, R2, I1)"
Write-Host "================================================================="

$port = 8081
$baseUri = "http://localhost:$port"
$projectRoot = "D:\Projects\DataPulse Ai"
$backendDir = "$projectRoot\backend"
$testingDir = "$projectRoot\testing"
$sampleCsv = "$testingDir\sample.csv"
$hugeCsv = "$testingDir\huge.csv"
$emptyCsv = "$testingDir\empty.csv"
$logFile = "$testingDir\server_test.log"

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
    for ($i = 0; $i -lt 10; $i++) {
        $listening = netstat -ano | Select-String ":$p\s" | Where-Object { $_ -match "LISTENING" }
        if (-not $listening) { break }
        Start-Sleep -Seconds 1
    }
}

Stop-ServerOnPort $port
Stop-ServerOnPort 8082

$results = [System.Collections.Generic.List[PSCustomObject]]::new()

function Record-Test($name, $passed, $expected, $actual, $details) {
    $results.Add([PSCustomObject]@{
        Test = $name
        Passed = $passed
        Expected = $expected
        Actual = $actual
        Details = $details
    })
    $statusStr = if ($passed) { "[PASS]" } else { "[FAIL]" }
    Write-Host "$statusStr $name"
    Write-Host "       Expected: $expected | Actual: $actual"
    if (-not $passed -or ($details -and $details.Length -lt 250)) {
        Write-Host "       Details: $details"
    }
}

function Exec-Curl {
    param([Parameter(ValueFromRemainingArguments=$true)][string[]]$curlArgs)
    $output = & curl.exe @curlArgs
    $text = ($output -join "`n").Trim()
    $lines = $text.Split("`n")
    $statusCode = $lines[-1].Trim()
    $body = ""
    if ($lines.Length -gt 1) {
        $body = ($lines[0..($lines.Length - 2)] -join "`n").Trim()
    }
    return [PSCustomObject]@{
        StatusCode = $statusCode
        Body = $body
        Raw = $text
    }
}

# ---------------------------------------------------------
# Step 1: Start Server with Default 500MB Configuration
# ---------------------------------------------------------
Write-Host "`n[Step 1] Starting DataPulse API server on port $port (default 500MB limit)..."
if (Test-Path $logFile) { Remove-Item -Force $logFile }

$pinfo = New-Object System.Diagnostics.ProcessStartInfo
$pinfo.FileName = "cmd.exe"
$pinfo.Arguments = "/c mvnw.cmd spring-boot:run -pl data-pulse-api > `"$logFile`" 2>&1"
$pinfo.WorkingDirectory = $backendDir
$pinfo.UseShellExecute = $false
$pinfo.CreateNoWindow = $true

$serverProc = [System.Diagnostics.Process]::Start($pinfo)

$ready = $false
for ($i = 0; $i -lt 45; $i++) {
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
    Write-Host "[ERROR] Server failed to start within 45s. Tail of $logFile :"
    if (Test-Path $logFile) { Get-Content $logFile -Tail 30 }
    Stop-ServerOnPort $port
    exit 1
}

Write-Host "[SUCCESS] DataPulse API is UP and healthy on port $port.`n"

# ---------------------------------------------------------
# Test Setup: Create a dataset
# ---------------------------------------------------------
$createBody = @{
    workspaceId = "00000000-0000-0000-0000-000000000001"
    dataSourceId = "00000000-0000-0000-0000-000000000002"
    name = "Verification Suite Dataset"
    description = "Dataset for R1, R2, and I1 regression verification"
} | ConvertTo-Json

$datasetId = $null
try {
    $res = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets" -Method Post -Body $createBody -ContentType "application/json"
    $datasetId = $res.id
    Record-Test "Setup: Create dataset entity" ($null -ne $datasetId) "HTTP 201 with UUID" "id: $datasetId" ($res | ConvertTo-Json -Compress)
} catch {
    Record-Test "Setup: Create dataset entity" $false "HTTP 201 with UUID" $_.Exception.Message "Failed to create"
}

# ---------------------------------------------------------
# Test Case 1: Small file upload (< 1 MB) -> 201 Created
# ---------------------------------------------------------
if ($datasetId) {
    $res = Exec-Curl "-s" "-w" "`n%{http_code}" "-F" "file=@$sampleCsv" "-X" "POST" "$baseUri/api/v1/datasets/$datasetId/versions"
    $pass = ($res.StatusCode -eq "201")
    Record-Test "Test Case 1 (R2): Small file upload (< 1 MB sample.csv)" $pass "HTTP 201" "HTTP $($res.StatusCode)" $res.Body
}

# ---------------------------------------------------------
# Test Case 2: File above 1 MB (3.2 MB huge.csv) -> 201 Created (Fixes R2!)
# ---------------------------------------------------------
if ($datasetId) {
    $res = Exec-Curl "-s" "-w" "`n%{http_code}" "-F" "file=@$hugeCsv" "-X" "POST" "$baseUri/api/v1/datasets/$datasetId/versions"
    $pass = ($res.StatusCode -eq "201")
    Record-Test "Test Case 2 (R2): File above 1 MB (3.2 MB huge.csv)" $pass "HTTP 201" "HTTP $($res.StatusCode)" $res.Body
}

# ---------------------------------------------------------
# Test Case 4: Malformed JSON syntax -> 400 Bad Request (Fixes R1, Req 2)
# ---------------------------------------------------------
$res = Exec-Curl "-s" "-w" "`n%{http_code}" "-X" "POST" "$baseUri/api/v1/datasets" "-H" "Content-Type: application/json" "-d" '{"name": bad,,}'
$pass = ($res.StatusCode -eq "400" -and $res.Body -match "Malformed JSON" -and $res.Body -notmatch "com\.fasterxml\.jackson")
Record-Test "Test Case 4 (R1/Req 2): Malformed JSON syntax sanitized (no Jackson leak)" $pass "HTTP 400 without raw Jackson exception" "HTTP $($res.StatusCode)" $res.Body

# ---------------------------------------------------------
# Test Case 5: Invalid UUID in path -> 400 Bad Request (Fixes R1)
# ---------------------------------------------------------
$res = Exec-Curl "-s" "-w" "`n%{http_code}" "$baseUri/api/v1/datasets/not-a-uuid"
$pass = ($res.StatusCode -eq "400" -and $res.Body -match "Invalid UUID format: 'not-a-uuid'")
Record-Test "Test Case 5 (R1): Invalid UUID path parameter" $pass "HTTP 400 with 'Invalid UUID format'" "HTTP $($res.StatusCode)" $res.Body

# ---------------------------------------------------------
# Test Case 6A: Bean Validation failure (empty JSON {}) -> 400 Bad Request
# ---------------------------------------------------------
$res = Exec-Curl "-s" "-w" "`n%{http_code}" "-X" "POST" "$baseUri/api/v1/datasets" "-H" "Content-Type: application/json" "-d" "{}"
$pass = ($res.StatusCode -eq "400" -and $res.Body -match "Validation Failed")
Record-Test "Test Case 6A (R1): Missing required JSON fields" $pass "HTTP 400 with 'Validation Failed'" "HTTP $($res.StatusCode)" $res.Body

# ---------------------------------------------------------
# Test Case 6B: Missing multipart 'file' part -> 400 Bad Request
# ---------------------------------------------------------
if ($datasetId) {
    $res = Exec-Curl "-s" "-w" "`n%{http_code}" "-X" "POST" "$baseUri/api/v1/datasets/$datasetId/versions"
    $pass = ($res.StatusCode -eq "400")
    Record-Test "Test Case 6B (R1): Missing multipart 'file' part" $pass "HTTP 400" "HTTP $($res.StatusCode)" $res.Body
}

# ---------------------------------------------------------
# Test Case 6C: Empty file (0 bytes) upload -> 400 Bad Request
# ---------------------------------------------------------
if ($datasetId) {
    $res = Exec-Curl "-s" "-w" "`n%{http_code}" "-F" "file=@$emptyCsv" "-X" "POST" "$baseUri/api/v1/datasets/$datasetId/versions"
    $pass = ($res.StatusCode -eq "400" -and $res.Body -match "Uploaded file cannot be empty")
    Record-Test "Test Case 6C (R1): Empty file (0 bytes) upload" $pass "HTTP 400 with 'Uploaded file cannot be empty'" "HTTP $($res.StatusCode)" $res.Body
}

# ---------------------------------------------------------
# Test Case 7: Non-existent dataset ID -> 404 Not Found (ResourceNotFoundException)
# ---------------------------------------------------------
$randomUuid = "11111111-2222-3333-4444-555555555555"
$res = Exec-Curl "-s" "-w" "`n%{http_code}" "-F" "file=@$sampleCsv" "-X" "POST" "$baseUri/api/v1/datasets/$randomUuid/versions"
$pass = ($res.StatusCode -eq "404" -and $res.Body -match "Dataset not found")
Record-Test "Test Case 7 (Req 1): Non-existent dataset ID (ResourceNotFoundException)" $pass "HTTP 404 with 'Dataset not found'" "HTTP $($res.StatusCode)" $res.Body

# ---------------------------------------------------------
# Test Case 8A: Valid X-Trace-ID and X-Correlation-ID preserved
# ---------------------------------------------------------
$testUuidTrace = "99999999-8888-7777-6666-555555555555"
$testCorrelation = "corr-suite-777"
$resRaw = & curl.exe -s -i "$baseUri/api/v1/datasets/not-a-uuid" -H "X-Trace-ID: $testUuidTrace" -H "X-Correlation-ID: $testCorrelation"
$rawOutput = ($resRaw -join "`n")
$hasTraceHeader = $rawOutput -match "X-Trace-ID: $testUuidTrace"
$hasCorrHeader = $rawOutput -match "X-Correlation-ID: $testCorrelation"
Record-Test "Test Case 8A (Req 3): Valid X-Trace-ID & X-Correlation-ID preserved in headers" ($hasTraceHeader -and $hasCorrHeader) "Both headers preserved" "Trace: $hasTraceHeader, Corr: $hasCorrHeader" $rawOutput

# ---------------------------------------------------------
# Test Case 8B: Malicious/invalid X-Trace-ID sanitized to safe UUID
# ---------------------------------------------------------
$resRaw = & curl.exe -s -i "$baseUri/api/v1/datasets/not-a-uuid" -H "X-Trace-ID: <script>alert('xss')</script>" -H "X-Correlation-ID: [bad/chars]"
$rawOutput = ($resRaw -join "`n")
$scriptLeaked = $rawOutput -match "<script>"
$hasSafeTrace = $rawOutput -match "X-Trace-ID: [0-9a-fA-F-]{36}"
$hasSafeCorr = $rawOutput -match "X-Correlation-ID: [0-9a-fA-F-]{36}"
$pass = (-not $scriptLeaked -and $hasSafeTrace -and $hasSafeCorr)
Record-Test "Test Case 8B (Req 3): Malicious X-Trace-ID & X-Correlation-ID sanitized to safe UUID" $pass "Sanitized UUIDs, no script tag" "Leaked: $scriptLeaked, Safe UUID Trace: $hasSafeTrace, Corr: $hasSafeCorr" $rawOutput

# ---------------------------------------------------------
# Test Case 9: ApiErrorResponse backward compatibility (Req 5)
# ---------------------------------------------------------
$res = Exec-Curl "-s" "$baseUri/api/v1/datasets/not-a-uuid"
$hasErrorKey = $res.Raw -match '"error":'
$hasMessageKey = $res.Raw -match '"message":'
$hasStatusKey = $res.Raw -match '"status":\s*400'
$hasTraceKey = $res.Raw -match '"traceId":'
$passCompat = ($hasErrorKey -and $hasMessageKey -and $hasStatusKey -and $hasTraceKey)
Record-Test "Test Case 9 (Req 5): ApiErrorResponse contains both 'error' and 'message' keys" $passCompat "JSON has error, message, status, traceId" "Keys present: error=$hasErrorKey, message=$hasMessageKey, status=$hasStatusKey, trace=$hasTraceKey" $res.Raw

# Stop Step 1 server
Write-Host "`nStopping server from Step 1..."
Stop-ServerOnPort $port
Start-Sleep -Seconds 3

# ---------------------------------------------------------
# Test Case 3: Oversized upload -> 413 Payload Too Large (Fixes I1)
# ---------------------------------------------------------
$port413 = 8082
$baseUri413 = "http://localhost:$port413"
Write-Host "`n[Step 2] Testing HTTP 413 rejection with 1MB configured file limit on port $port413..."
$logFile413 = "$testingDir\server_413.log"
if (Test-Path $logFile413) { Remove-Item -Force $logFile413 }

$pinfo413 = New-Object System.Diagnostics.ProcessStartInfo
$pinfo413.FileName = "cmd.exe"
$pinfo413.Arguments = "/c mvnw.cmd spring-boot:run -pl data-pulse-api > `"$logFile413`" 2>&1"
$pinfo413.WorkingDirectory = $backendDir
$pinfo413.UseShellExecute = $false
$pinfo413.CreateNoWindow = $true
$pinfo413.EnvironmentVariables["SERVER_PORT"] = "8082"
$pinfo413.EnvironmentVariables["SPRING_SERVLET_MULTIPART_MAX_FILE_SIZE"] = "1MB"
$pinfo413.EnvironmentVariables["SPRING_SERVLET_MULTIPART_MAX_REQUEST_SIZE"] = "2MB"

$proc413 = [System.Diagnostics.Process]::Start($pinfo413)

$ready413 = $false
for ($i = 0; $i -lt 45; $i++) {
    Start-Sleep -Seconds 1
    try {
        $resp = Invoke-WebRequest -Uri "$baseUri413/actuator/health" -UseBasicParsing -TimeoutSec 2 -ErrorAction SilentlyContinue
        if ($resp.StatusCode -eq 200) {
            $ready413 = $true
            break
        }
    } catch {}
}

if (-not $ready413) {
    Write-Host "[ERROR] 1MB-limited server failed to start within 45s on port $port413. Tail of $logFile413 :"
    if (Test-Path $logFile413) { Get-Content $logFile413 -Tail 30 }
} else {
    Write-Host "[SUCCESS] 1MB-limited server is UP on port $port413.`n"
    # Create dataset on server 2
    $resCreate2 = Invoke-RestMethod -Uri "$baseUri413/api/v1/datasets" -Method Post -Body $createBody -ContentType "application/json"
    $targetId = $resCreate2.id

    # huge.csv is 3.2 MB > 1 MB configured limit
    $res = Exec-Curl "-s" "-w" "`n%{http_code}" "-F" "file=@$hugeCsv" "-X" "POST" "$baseUri413/api/v1/datasets/$targetId/versions"
    $pass = ($res.StatusCode -eq "413" -and $res.Body -match "Payload Too Large")
    Record-Test "Test Case 3 (I1): Oversized file upload (> 1 MB huge.csv) returns HTTP 413" $pass "HTTP 413 Payload Too Large" "HTTP $($res.StatusCode)" $res.Body
}

Write-Host "`nStopping server from Step 2..."
Stop-ServerOnPort $port413

Write-Host "`n================================================================="
Write-Host "                TEST SUITE EXECUTION SUMMARY                    "
Write-Host "================================================================="
$passedCount = ($results | Where-Object { $_.Passed }).Count
$failedCount = ($results | Where-Object { -not $_.Passed }).Count
Write-Host "TOTAL TESTS: $($results.Count) | PASSED: $passedCount | FAILED: $failedCount`n"
