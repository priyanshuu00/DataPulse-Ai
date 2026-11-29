# Step 5: Frontend Live API Integration Validation
$ErrorActionPreference = "Continue"

$workspaceRoot = $PSScriptRoot
if ($workspaceRoot.EndsWith("testing")) {
    $workspaceRoot = Split-Path $workspaceRoot -Parent
}
Set-Location $workspaceRoot
$backendDir = Join-Path $workspaceRoot "backend"
$frontendDir = Join-Path $workspaceRoot "frontend"
$baseUri = "http://localhost:8081"
$frontendUri = "http://localhost:3000"

Write-Host "================================================================="
Write-Host "         DataPulse AI - Step 5 Frontend API Validation           "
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
        return $false
    } catch {
        return $false
    }
}

try {
    # 1. Clean up ports
    Stop-PortProcess 8081
    Stop-PortProcess 3000
    Remove-Item (Join-Path $workspaceRoot "backend\data-pulse-api\.data\db\datapulse_db.lock.db") -Force -ErrorAction SilentlyContinue

    # 2. Start API
    Write-Host "Starting API on port 8081..."
    $apiLog = Join-Path $workspaceRoot "testing\api_step5.log"
    if (Test-Path $apiLog) { Remove-Item $apiLog -Force }
    $apiPinfo = New-Object System.Diagnostics.ProcessStartInfo
    $apiPinfo.FileName = "cmd.exe"
    $apiPinfo.Arguments = "/c set MAVEN_OPTS=-Xms64m -Xmx256m && .\mvnw.cmd spring-boot:run -pl data-pulse-api -Dspring-boot.run.main-class=com.datapulse.ai.api.DataPulseApplication `"-Dspring-boot.run.jvmArguments=-Xms256m -Xmx512m`" -Dspring-boot.run.arguments=`"--server.port=8081`" > `"$apiLog`" 2>&1"
    $apiPinfo.WorkingDirectory = $backendDir
    $apiPinfo.UseShellExecute = $false
    $apiPinfo.CreateNoWindow = $true
    $apiProc = [System.Diagnostics.Process]::Start($apiPinfo)

    $apiUp = $false
    $waitA = 0
    while ($waitA -lt 60) {
        Start-Sleep -Seconds 2
        $waitA += 2
        try {
            $code = & curl.exe -s -o NUL -w "%{http_code}" "$baseUri/actuator/health"
            if ($code -eq "200") {
                $apiUp = $true
                break
            }
        } catch {}
    }
    Assert-Check "5.1: API health endpoint active on port 8081" ($apiUp) "API failed to start on 8081"

    # 3. Check CORS preflight from frontend origin
    $corsHeaders = & curl.exe -s -I -X OPTIONS "$baseUri/api/v1/datasets" `
        -H "Origin: http://localhost:3000" `
        -H "Access-Control-Request-Method: GET" `
        -H "Access-Control-Request-Headers: Content-Type,X-Correlation-ID,X-Trace-ID"
    $hasCorsOrigin = $corsHeaders | Select-String "access-control-allow-origin"
    $corsStatus = ($corsHeaders | Select-String "HTTP/").Line
    Assert-Check "5.2: CORS preflight succeeds for http://localhost:3000" ($hasCorsOrigin -ne $null) "Missing Access-Control-Allow-Origin header"

    # 4. Check API datasets endpoint directly with frontend headers
    $apiDatasets = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets" -Headers @{ "Origin" = "http://localhost:3000" }
    Assert-Check "5.3: GET /api/v1/datasets returns valid JSON array" ($apiDatasets -ne $null) "Datasets endpoint returned null"

    # 5. Check active-jobs endpoint
    $activeJobs = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/active-jobs" -Headers @{ "Origin" = "http://localhost:3000" }
    Assert-Check "5.4: GET /api/v1/datasets/active-jobs returns activeJobs count" ($activeJobs.activeJobs -ne $null) "Active jobs returned null"

    # 6. Start frontend production server (npm run start)
    Write-Host "Starting Frontend on port 3000..."
    $feLog = Join-Path $workspaceRoot "testing\frontend_step5.log"
    if (Test-Path $feLog) { Remove-Item $feLog -Force }
    $fePinfo = New-Object System.Diagnostics.ProcessStartInfo
    $fePinfo.FileName = "cmd.exe"
    $fePinfo.Arguments = "/c npm run start -- -p 3000 > `"$feLog`" 2>&1"
    $fePinfo.WorkingDirectory = $frontendDir
    $fePinfo.UseShellExecute = $false
    $fePinfo.CreateNoWindow = $true
    $feProc = [System.Diagnostics.Process]::Start($fePinfo)

    $feUp = $false
    $waitF = 0
    while ($waitF -lt 40) {
        Start-Sleep -Seconds 2
        $waitF += 2
        try {
            $feCode = & curl.exe -s -o NUL -w "%{http_code}" "$frontendUri"
            if ($feCode -eq "200") {
                $feUp = $true
                break
            }
        } catch {}
    }
    Assert-Check "5.5: Frontend server active and returns HTTP 200 on port 3000" ($feUp) "Frontend failed to start on 3000"

    # 7. Check datasets page rendering
    $datasetsPageCode = & curl.exe -s -o NUL -w "%{http_code}" "$frontendUri/datasets"
    Assert-Check "5.6: Frontend /datasets route renders HTTP 200" ($datasetsPageCode -eq "200") "Route returned HTTP $datasetsPageCode"

    # 8. Check for any console errors in frontend log
    $feLogContent = ""
    if (Test-Path $feLog) {
        $feLogContent = Get-Content $feLog -Raw -ErrorAction SilentlyContinue
    }
    $hasNetworkError = $feLogContent -match "\[API Error\].*Network Error"
    Assert-Check "5.7: Zero [API Error] Network Error in frontend server logs" (-not $hasNetworkError) "Found Network Error in log"

} finally {
    Write-Host "`nStopping frontend and API test processes..."
    if ($feProc -and -not $feProc.HasExited) {
        & taskkill.exe /F /T /PID $feProc.Id 2>$null
    }
    if ($apiProc -and -not $apiProc.HasExited) {
        & taskkill.exe /F /T /PID $apiProc.Id 2>$null
    }
    Stop-PortProcess 3000
    Stop-PortProcess 8081
}

Write-Host "`n================================================================="
Write-Host "                STEP 5 VALIDATION SUMMARY                        "
Write-Host "================================================================="
$total = $results.Count
$passed = ($results.Values | Where-Object { $_ -eq "PASS" }).Count
$failed = $total - $passed
Write-Host "Total Tests: $total"
Write-Host "Passed:      $passed" -ForegroundColor Green
if ($failed -gt 0) {
    Write-Host "Failed:      $failed" -ForegroundColor Red
}
