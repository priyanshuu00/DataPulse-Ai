# =====================================================================
# DataPulse AI - Verification Test Suite: Task 2.5
# Dynamic Schema Column Type Inference & JSON Extraction
# =====================================================================
# Verifies:
#   1. CSV Dynamic Type Inference: INTEGER, DOUBLE, BOOLEAN, TIMESTAMP, STRING
#   2. CSV Nullability and nullCount tracking
#   3. CSV Numeric Promotion (INTEGER + DOUBLE -> DOUBLE)
#   4. CSV Inconsistent Type Fallback (INTEGER/BOOLEAN + STRING -> STRING)
#   5. CSV All-Null column handling (defaults to STRING with isNullable=true)
#   6. JSON Array of Objects Type Inference
#   7. JSON Union of Keys across heterogeneous objects
#   8. JSON Missing/Nullable field tracking
#   9. JSON Numeric Promotion & Safe Fallback
#  10. JSON Tabular Preview extraction (GET /datasets/{id}/versions/{versionId}/preview)
#  11. Single JSON Root Object extraction
#  12. Empty JSON array ([]) and Malformed JSON safety (status UPLOADED, no 500)
#  13. Empty CSV file safety
#  14. Regressions defense: 404 for missing schema recommendations, 200 for valid schema recommendations, ownership checks, soft deletion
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
Write-Host "  DataPulse AI - Verification Test: Task 2.5 Dynamic Schema"
Write-Host "================================================================="

# Clean up stale DB locks
$dbDir = Join-Path $workspaceRoot "backend\data-pulse-api\.data\db"
if (Test-Path $dbDir) {
    Get-ChildItem -Path $dbDir -Filter "*.lock.db" -ErrorAction SilentlyContinue | Remove-Item -Force -ErrorAction SilentlyContinue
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

# Start API server
Write-Host "`nStarting DataPulse API server on port $port..."
$serverLog = Join-Path $workspaceRoot "testing\task_2_5_server.log"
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

# Helper to create temporary files
$tempFiles = @()
function New-TempTestFile($filename, $content) {
    $path = Join-Path $workspaceRoot "testing\$filename"
    if ([string]::IsNullOrEmpty($content)) {
        [System.IO.File]::WriteAllBytes($path, [byte[]]@())
    } else {
        [System.IO.File]::WriteAllText($path, $content, [System.Text.Encoding]::UTF8)
    }
    $script:tempFiles += $path
    return $path
}

try {
    # Create test dataset
    $createBody = @{
        workspaceId = "11111111-1111-1111-1111-111111111111"
        dataSourceId = "22222222-2222-2222-2222-222222222222"
        name = "Schema-Inference-Dataset"
        description = "Task 2.5 Dynamic Schema Inference Verification"
    } | ConvertTo-Json

    $dataset = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets" -Method Post -Body $createBody -ContentType "application/json"
    $datasetId = $dataset.id
    Assert-Condition "T1" "Dataset created successfully" ($null -ne $datasetId) "ID: $datasetId"

    # =====================================================================
    # Test Group 1: Rich CSV Type Inference (INTEGER, DOUBLE, BOOLEAN, TIMESTAMP, STRING)
    # =====================================================================
    Write-Host "`n=== Test Group 1: Rich CSV Dynamic Type Inference ==="

    $csv1Content = @"
id,full_name,score,is_active,created_at
1,Alice Smith,98.5,true,2026-03-31T09:00:00Z
2,Bob Jones,85.25,false,2026-04-01T14:30:00Z
3,Charlie Brown,91.0,true,2026-04-02T18:15:00Z
"@
    $csv1Path = New-TempTestFile "rich_sample.csv" $csv1Content

    $respCsv1 = & curl.exe -s -F "file=@$csv1Path;filename=rich_sample.csv" "$baseUri/api/v1/datasets/$datasetId/versions"
    $jsonCsv1 = $respCsv1 | ConvertFrom-Json
    $verCsv1Id = $jsonCsv1.id

    Assert-Condition "T2" "Rich CSV uploaded and status is READY" ($jsonCsv1.status -eq "READY") "Status: $($jsonCsv1.status)"
    Assert-Condition "T3" "Rich CSV rowCount is 3" ($jsonCsv1.rowCount -eq 3) "RowCount: $($jsonCsv1.rowCount)"

    # Query schema
    $schemaCsv1 = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions/$verCsv1Id/schema" -Method Get
    $colsCsv1 = @{}
    foreach ($c in $schemaCsv1.columns) { $colsCsv1[$c.name] = $c }

    Assert-Condition "T4" "CSV: 'id' inferred as INTEGER" ($colsCsv1["id"].dataType -eq "INTEGER" -and -not $colsCsv1["id"].isNullable) "Type: $($colsCsv1['id'].dataType)"
    Assert-Condition "T5" "CSV: 'full_name' inferred as STRING" ($colsCsv1["full_name"].dataType -eq "STRING") "Type: $($colsCsv1['full_name'].dataType)"
    Assert-Condition "T6" "CSV: 'score' inferred as DOUBLE" ($colsCsv1["score"].dataType -eq "DOUBLE") "Type: $($colsCsv1['score'].dataType)"
    Assert-Condition "T7" "CSV: 'is_active' inferred as BOOLEAN" ($colsCsv1["is_active"].dataType -eq "BOOLEAN") "Type: $($colsCsv1['is_active'].dataType)"
    Assert-Condition "T8" "CSV: 'created_at' inferred as TIMESTAMP" ($colsCsv1["created_at"].dataType -eq "TIMESTAMP") "Type: $($colsCsv1['created_at'].dataType)"
    Assert-Condition "T9" "CSV: sampleValues populated for columns" ($colsCsv1["id"].sampleValues -match "1" -and $colsCsv1["full_name"].sampleValues -match "Alice") "Sample: $($colsCsv1['full_name'].sampleValues)"

    # =====================================================================
    # Test Group 2: CSV Nullability and All-Null Column
    # =====================================================================
    Write-Host "`n=== Test Group 2: CSV Nullability Tracking ==="

    $csvNullContent = @"
id,optional_num,all_empty
1,,
2,100,
3,null,
"@
    $csvNullPath = New-TempTestFile "null_sample.csv" $csvNullContent
    $respNull = & curl.exe -s -F "file=@$csvNullPath;filename=null_sample.csv" "$baseUri/api/v1/datasets/$datasetId/versions"
    $jsonNull = $respNull | ConvertFrom-Json
    $verNullId = $jsonNull.id

    $schemaNull = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions/$verNullId/schema" -Method Get
    $colsNull = @{}
    foreach ($c in $schemaNull.columns) { $colsNull[$c.name] = $c }

    Assert-Condition "T10" "CSV: 'optional_num' isNullable is true and nullCount is 2" ($colsNull["optional_num"].isNullable -and $colsNull["optional_num"].nullCount -eq 2) "Nullable: $($colsNull['optional_num'].isNullable), NullCount: $($colsNull['optional_num'].nullCount)"
    Assert-Condition "T11" "CSV: 'all_empty' defaults to STRING with isNullable=true" ($colsNull["all_empty"].dataType -eq "STRING" -and $colsNull["all_empty"].isNullable) "Type: $($colsNull['all_empty'].dataType)"

    # =====================================================================
    # Test Group 3: CSV Type Promotion and Incompatible Fallback
    # =====================================================================
    Write-Host "`n=== Test Group 3: CSV Type Promotion ==="

    $csvPromoteContent = @"
numeric_col,inconsistent_col
10,100
20.5,hello
30,true
"@
    $csvPromotePath = New-TempTestFile "promote_sample.csv" $csvPromoteContent
    $respPromote = & curl.exe -s -F "file=@$csvPromotePath;filename=promote_sample.csv" "$baseUri/api/v1/datasets/$datasetId/versions"
    $jsonPromote = $respPromote | ConvertFrom-Json
    $verPromoteId = $jsonPromote.id

    $schemaPromote = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions/$verPromoteId/schema" -Method Get
    $colsPromote = @{}
    foreach ($c in $schemaPromote.columns) { $colsPromote[$c.name] = $c }

    Assert-Condition "T12" "CSV: INTEGER + DOUBLE promotes to DOUBLE" ($colsPromote["numeric_col"].dataType -eq "DOUBLE") "Type: $($colsPromote['numeric_col'].dataType)"
    Assert-Condition "T13" "CSV: Inconsistent types (int+str+bool) fall back to STRING" ($colsPromote["inconsistent_col"].dataType -eq "STRING") "Type: $($colsPromote['inconsistent_col'].dataType)"

    # =====================================================================
    # Test Group 4: JSON Array Dynamic Schema Extraction
    # =====================================================================
    Write-Host "`n=== Test Group 4: JSON Array Dynamic Schema Extraction ==="

    $jsonArrContent = @"
[
  {"id": 101, "product": "Widget A", "price": 19.99, "in_stock": true, "updated_at": "2026-03-31T12:00:00Z"},
  {"id": 102, "product": "Widget B", "price": 49.50, "in_stock": false, "updated_at": "2026-04-01T08:45:00Z"}
]
"@
    $jsonArrPath = New-TempTestFile "products.json" $jsonArrContent
    $respJsonArr = & curl.exe -s -F "file=@$jsonArrPath;filename=products.json" "$baseUri/api/v1/datasets/$datasetId/versions"
    $jsonArr = $respJsonArr | ConvertFrom-Json
    $verJsonArrId = $jsonArr.id

    Assert-Condition "T14" "JSON Array uploaded and status is READY with rowCount 2" ($jsonArr.status -eq "READY" -and $jsonArr.rowCount -eq 2) "Status: $($jsonArr.status), Rows: $($jsonArr.rowCount)"

    $schemaJsonArr = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions/$verJsonArrId/schema" -Method Get
    $colsJsonArr = @{}
    foreach ($c in $schemaJsonArr.columns) { $colsJsonArr[$c.name] = $c }

    Assert-Condition "T15" "JSON: 'id' is INTEGER" ($colsJsonArr["id"].dataType -eq "INTEGER") "Type: $($colsJsonArr['id'].dataType)"
    Assert-Condition "T16" "JSON: 'product' is STRING" ($colsJsonArr["product"].dataType -eq "STRING") "Type: $($colsJsonArr['product'].dataType)"
    Assert-Condition "T17" "JSON: 'price' is DOUBLE" ($colsJsonArr["price"].dataType -eq "DOUBLE") "Type: $($colsJsonArr['price'].dataType)"
    Assert-Condition "T18" "JSON: 'in_stock' is BOOLEAN" ($colsJsonArr["in_stock"].dataType -eq "BOOLEAN") "Type: $($colsJsonArr['in_stock'].dataType)"
    Assert-Condition "T19" "JSON: 'updated_at' is TIMESTAMP" ($colsJsonArr["updated_at"].dataType -eq "TIMESTAMP") "Type: $($colsJsonArr['updated_at'].dataType)"

    # =====================================================================
    # Test Group 5: JSON Heterogeneous Keys and Missing Fields
    # =====================================================================
    Write-Host "`n=== Test Group 5: JSON Heterogeneous Keys & Nullability ==="

    $jsonHeteroContent = @"
[
  {"field_a": 1, "field_b": "Alpha"},
  {"field_a": 2, "field_c": true},
  {"field_b": "Beta"}
]
"@
    $jsonHeteroPath = New-TempTestFile "hetero.json" $jsonHeteroContent
    $respHetero = & curl.exe -s -F "file=@$jsonHeteroPath;filename=hetero.json" "$baseUri/api/v1/datasets/$datasetId/versions"
    $jsonHetero = $respHetero | ConvertFrom-Json
    $verHeteroId = $jsonHetero.id

    $schemaHetero = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions/$verHeteroId/schema" -Method Get
    $colsHetero = @{}
    foreach ($c in $schemaHetero.columns) { $colsHetero[$c.name] = $c }

    Assert-Condition "T20" "JSON: union of all keys extracted (field_a, field_b, field_c)" ($colsHetero.ContainsKey("field_a") -and $colsHetero.ContainsKey("field_b") -and $colsHetero.ContainsKey("field_c")) "Keys: $($colsHetero.Keys -join ', ')"
    Assert-Condition "T21" "JSON: field_a nullCount=1 and isNullable=true" ($colsHetero["field_a"].isNullable -and $colsHetero["field_a"].nullCount -eq 1) "NullCount: $($colsHetero['field_a'].nullCount)"
    Assert-Condition "T22" "JSON: field_c nullCount=2 and isNullable=true" ($colsHetero["field_c"].isNullable -and $colsHetero["field_c"].nullCount -eq 2) "NullCount: $($colsHetero['field_c'].nullCount)"

    # =====================================================================
    # Test Group 6: JSON Preview Extraction
    # =====================================================================
    Write-Host "`n=== Test Group 6: JSON Tabular Preview Support ==="

    $prevJson = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions/$verJsonArrId/preview" -Method Get
    Assert-Condition "T23" "JSON preview returns HTTP 200 with columns list" ($prevJson.columns.Count -ge 5) "Columns count: $($prevJson.columns.Count)"
    Assert-Condition "T24" "JSON preview returns rows matching records" ($prevJson.rows.Count -eq 2 -and $prevJson.rows[0].product -eq "Widget A") "Row 0 product: $($prevJson.rows[0].product)"

    # =====================================================================
    # Test Group 7: Single JSON Root Object
    # =====================================================================
    Write-Host "`n=== Test Group 7: Single JSON Root Object ==="

    $jsonSingleContent = '{"config_id": 999, "enabled": true, "setting_name": "Dark Mode"}'
    $jsonSinglePath = New-TempTestFile "single.json" $jsonSingleContent
    $respSingle = & curl.exe -s -F "file=@$jsonSinglePath;filename=single.json" "$baseUri/api/v1/datasets/$datasetId/versions"
    $jsonSingle = $respSingle | ConvertFrom-Json
    $verSingleId = $jsonSingle.id

    Assert-Condition "T25" "Single JSON root object rowCount is 1 and status is READY" ($jsonSingle.status -eq "READY" -and $jsonSingle.rowCount -eq 1) "Rows: $($jsonSingle.rowCount)"
    $schemaSingle = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets/$datasetId/versions/$verSingleId/schema" -Method Get
    $colsSingle = @{}
    foreach ($c in $schemaSingle.columns) { $colsSingle[$c.name] = $c }
    Assert-Condition "T26" "Single JSON root object columns extracted" ($colsSingle["config_id"].dataType -eq "INTEGER" -and $colsSingle["enabled"].dataType -eq "BOOLEAN") "ConfigId type: $($colsSingle['config_id'].dataType)"

    # =====================================================================
    # Test Group 8: Empty and Malformed JSON & CSV Safety
    # =====================================================================
    Write-Host "`n=== Test Group 8: Empty & Malformed Files Handling ==="

    # Empty JSON array
    $emptyJsonPath = New-TempTestFile "empty.json" "[]"
    $respEmptyJson = & curl.exe -s -F "file=@$emptyJsonPath;filename=empty.json" "$baseUri/api/v1/datasets/$datasetId/versions"
    $jsonEmptyJson = $respEmptyJson | ConvertFrom-Json
    Assert-Condition "T27" "Empty JSON array [] is saved as UPLOADED with null schemaId" ($jsonEmptyJson.status -eq "UPLOADED" -and $null -eq $jsonEmptyJson.schemaId) "Status: $($jsonEmptyJson.status), schemaId: $($jsonEmptyJson.schemaId)"

    # Malformed JSON
    $malformedJsonPath = New-TempTestFile "malformed.json" '[{"id": 1, "unclosed_string": '
    $codeMalformed = & curl.exe -s -o NUL -w "%{http_code}" -F "file=@$malformedJsonPath;filename=malformed.json" "$baseUri/api/v1/datasets/$datasetId/versions"
    Assert-Condition "T28" "Malformed JSON returns HTTP 201 without crashing server" ($codeMalformed -eq "201") "HttpCode: $codeMalformed"

    # Zero-byte upload rejection (Phase 1 contract)
    $zeroByteCsvPath = New-TempTestFile "zero_byte.csv" ""
    $codeZero = & curl.exe -s -o NUL -w "%{http_code}" -F "file=@$zeroByteCsvPath;filename=zero_byte.csv" "$baseUri/api/v1/datasets/$datasetId/versions"
    Assert-Condition "T29" "Zero-byte upload returns HTTP 400 per Phase 1 contract" ($codeZero -eq "400") "HttpCode: $codeZero"

    # CSV with only blank lines / no columns
    $blankCsvPath = New-TempTestFile "blank_lines.csv" "`n`n"
    $respBlankCsv = & curl.exe -s -F "file=@$blankCsvPath;filename=blank_lines.csv" "$baseUri/api/v1/datasets/$datasetId/versions"
    $jsonBlankCsv = $respBlankCsv | ConvertFrom-Json
    Assert-Condition "T29b" "CSV with blank lines is saved as UPLOADED with null schemaId" ($jsonBlankCsv.status -eq "UPLOADED" -and $null -eq $jsonBlankCsv.schemaId) "Status: $($jsonBlankCsv.status)"

    # =====================================================================
    # Test Group 9: Regressions Defense (Tasks 2.1 - 2.4)
    # =====================================================================
    Write-Host "`n=== Test Group 9: Regressions Defense ==="

    # Recommendations on version with NO schema returns 404 (Task 2.3)
    $verNoSchemaId = $jsonEmptyJson.id
    $codeRecNoSchema = & curl.exe -s -o NUL -w "%{http_code}" "$baseUri/api/v1/datasets/$datasetId/versions/$verNoSchemaId/recommendations"
    Assert-Condition "T30" "Missing schema recommendation request returns HTTP 404" ($codeRecNoSchema -eq "404") "HttpCode: $codeRecNoSchema"

    # Recommendations on version WITH schema returns 200 with rules (Task 2.3 & 2.4)
    $respRecSchema = & curl.exe -s -w "\n%{http_code}" "$baseUri/api/v1/datasets/$datasetId/versions/$verCsv1Id/recommendations"
    $linesRec = $respRecSchema -split "`n"
    $codeRecSchema = $linesRec[-1].Trim()
    $bodyRecSchema = ($linesRec[0..($linesRec.Length - 2)] -join "`n") | ConvertFrom-Json
    Assert-Condition "T31" "Valid schema recommendations return HTTP 200 with rules" ($codeRecSchema -eq "200" -and $bodyRecSchema.Count -gt 0) "Rules count: $($bodyRecSchema.Count)"

    # Version ownership check (Task 2.2)
    $otherDataset = Invoke-RestMethod -Uri "$baseUri/api/v1/datasets" -Method Post -Body (@{
        workspaceId = "11111111-1111-1111-1111-111111111111"
        dataSourceId = "22222222-2222-2222-2222-222222222222"
        name = "Other-Dataset"
        description = "Ownership boundary"
    } | ConvertTo-Json) -ContentType "application/json"
    $codeCross = & curl.exe -s -o NUL -w "%{http_code}" "$baseUri/api/v1/datasets/$($otherDataset.id)/versions/$verCsv1Id"
    Assert-Condition "T32" "Cross-dataset version access returns HTTP 404" ($codeCross -eq "404") "HttpCode: $codeCross"

    # Soft delete dataset (Task 2.1)
    $delCode = & curl.exe -s -o NUL -w "%{http_code}" -X DELETE "$baseUri/api/v1/datasets/$($otherDataset.id)"
    $getAfterDel = & curl.exe -s -o NUL -w "%{http_code}" "$baseUri/api/v1/datasets/$($otherDataset.id)"
    Assert-Condition "T33" "Soft deleted dataset returns HTTP 404 on subsequent get" ($delCode -eq "204" -and $getAfterDel -eq "404") "Del: $delCode, Get: $getAfterDel"

} finally {
    Write-Host "`nCleaning up temporary test files..."
    foreach ($tf in $tempFiles) {
        if (Test-Path $tf) { Remove-Item $tf -Force -ErrorAction SilentlyContinue }
    }

    Write-Host "Stopping API server on port $port..."
    Stop-ServerOnPort $port
}

# =====================================================================
# Summary Report
# =====================================================================
Write-Host "`n================================================================="
Write-Host "                     VERIFICATION SUMMARY                        "
Write-Host "================================================================="

$total = $results.Count
$passed = ($results.Values | Where-Object { $_.Pass }).Count
$failed = $total - $passed

Write-Host "Total Tests: $total"
Write-Host "Passed:      $passed"
Write-Host "Failed:      $failed"

if ($failed -gt 0) {
    Write-Host "`nFailed Tests:" -ForegroundColor Red
    foreach ($k in $results.Keys) {
        if (-not $results[$k].Pass) {
            Write-Host "  [$k] $($results[$k].Name) - Detail: $($results[$k].Detail)" -ForegroundColor Red
        }
    }
    exit 1
} else {
    Write-Host "`nALL TESTS PASSED! Dynamic Schema Inference & JSON Extraction verified." -ForegroundColor Green
    exit 0
}
