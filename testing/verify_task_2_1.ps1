$ErrorActionPreference = "Continue"

Write-Host "================================================================="
Write-Host "  DataPulse AI - Verification Test: Task 2.1 Soft Deletion Cascading"
Write-Host "================================================================="

$port = 8081
$baseUri = "http://localhost:$port"
$backendDir = "D:\Projects\DataPulse Ai\backend"
$sampleCsv = "D:\Projects\DataPulse Ai\testing\sample.csv"
$logFile = "D:\Projects\DataPulse Ai\testing\task_2_1_server.log"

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

Write-Host "[SUCCESS] DataPulse API server is UP on port $port.`n"

# 1. Fetch initial storage bytes from dashboard
$dash1 = Invoke-RestMethod -Uri "$baseUri/api/v1/dashboard/summary" -Method Get
$initialBytes = $dash1.storageUsedBytes
Write-Host "Step 1: Baseline Storage Bytes = $initialBytes ($($dash1.storageHumanReadable))"

# 2. Create a test dataset
$createBody = @{
    workspaceId = "00000000-0000-0000-0000-000000000001"
    dataSourceId = "00000000-0000-0000-0000-000000000002"
    name = "Task 2.1 Soft Deletion Cascade Dataset"
    description = "Testing soft deletion cascading and storage accounting"
} | ConvertTo-Json

$created = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets" -Method Post -Body $createBody -ContentType "application/json"
$datasetId = $created.id
Write-Host "Step 2: Created Dataset ID = $datasetId"

# 3. Upload file (using huge.csv = 3.2 MB for clear delta visibility)
$testFile = "D:\Projects\DataPulse Ai\testing\huge.csv"
$fileSize = (Get-Item $testFile).Length
$resUpload = & curl.exe -s -w "`n%{http_code}" -F "file=@$testFile" -X POST "$baseUri/api/v1/datasets/$datasetId/versions"
$uploadLines = ($resUpload -join "`n").Trim().Split("`n")
$uploadStatus = $uploadLines[-1].Trim()
Write-Host "Step 3: Uploaded file ($fileSize bytes) -> HTTP $uploadStatus"

# 4. Check storage bytes after upload
$dash2 = Invoke-RestMethod -Uri "$baseUri/api/v1/dashboard/summary" -Method Get
$afterUploadBytes = $dash2.storageUsedBytes
Write-Host "Step 4: Storage Bytes after upload = $afterUploadBytes (Delta: +$($afterUploadBytes - $initialBytes) bytes)"

# 5. Soft-delete the dataset
$resDel = & curl.exe -s -w "`n%{http_code}" -X DELETE "$baseUri/api/v1/datasets/$datasetId"
$delLines = ($resDel -join "`n").Trim().Split("`n")
$delStatus = $delLines[-1].Trim()
Write-Host "Step 5: Deleted dataset -> HTTP $delStatus"

# 6. Verify GET dataset returns 404
$resGet = & curl.exe -s -w "`n%{http_code}" "$baseUri/api/v1/datasets/$datasetId"
$getLines = ($resGet -join "`n").Trim().Split("`n")
$getStatus = $getLines[-1].Trim()
Write-Host "Step 6: GET deleted dataset -> HTTP $getStatus (Expected: 404)"

# 7. Check storage bytes after soft deletion
$dash3 = Invoke-RestMethod -Uri "$baseUri/api/v1/dashboard/summary" -Method Get
$afterDeleteBytes = $dash3.storageUsedBytes
Write-Host "Step 7: Storage Bytes after soft delete = $afterDeleteBytes (Restored to baseline: $($afterDeleteBytes -eq $initialBytes))"

Write-Host "`nStopping server..."
Stop-ServerOnPort $port

$passDelete = ($delStatus -eq "204")
$passGet404 = ($getStatus -eq "404")
$passStorageDrop = ($afterDeleteBytes -eq $initialBytes)

Write-Host "`n================================================================="
Write-Host "                    TASK 2.1 TEST SUMMARY                       "
Write-Host "================================================================="
Write-Host "Delete Dataset (HTTP 204)          : $(if ($passDelete) { 'PASS' } else { 'FAIL' })"
Write-Host "Deleted Dataset returns 404        : $(if ($passGet404) { 'PASS' } else { 'FAIL' })"
Write-Host "Storage Bytes Decremented to Base  : $(if ($passStorageDrop) { 'PASS' } else { 'FAIL' })"

if ($passDelete -and $passGet404 -and $passStorageDrop) {
    Write-Host "`n>>> ALL TASK 2.1 VERIFICATIONS PASSED SUCCESSFULLY! <<<`n"
    exit 0
} else {
    Write-Host "`n>>> TASK 2.1 VERIFICATION FAILED! <<<`n"
    exit 1
}

