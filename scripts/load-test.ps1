<#
.SYNOPSIS
  Sends many parallel transfers to banking-service and prints status counts, throughput and latency.

.DESCRIPTION
  Windows PowerShell 5.1, nothing to install. Real parallelism through a runspace pool: -Concurrency workers
  take transfers from one shared queue until -Total are done.
  Every request has its own Idempotency-Key and the correlation id load-<n> (n = 1..Total), so one request can be
  found in the logs and in Jaeger. Re-running the script re-uses load-1..load-N.

  -Mode mixed   half the transfers go A->B and half B->A, all at the same time. This makes the two accounts
                lock each other in opposite directions (the code always locks the lower account id first,
                so there must be no deadlock).
  -Mode hotspot every transfer goes A->B.

  Both accounts must exist and the source account(s) need enough balance: hotspot needs Total * Amount in PairA.

  Login: since Step 9 every call needs a token. The script signs in as 'admin' (admin may send from any account)
  with the password in the environment variable PAYWATCH_ADMIN_PASSWORD (the value you set in infra/.env).
  The password is never stored in this file and never printed.

.EXAMPLE
  $env:PAYWATCH_ADMIN_PASSWORD = '<the value from infra/.env>'
  powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\load-test.ps1 -Mode mixed -Total 200 -Concurrency 10
#>
[CmdletBinding()]
param(
    [int]$Total = 200,
    [int]$Concurrency = 10,
    [string]$PairA = 'ACC-1003',
    [string]$PairB = 'ACC-1004',
    [decimal]$Amount = 1,
    [ValidateSet('mixed', 'hotspot')]
    [string]$Mode = 'mixed',
    [string]$BaseUrl = 'http://localhost:8081',
    [int]$TimeoutSec = 60          # per request; a request stuck longer is counted as an error
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http

if ($Total -lt 1 -or $Concurrency -lt 1) { throw 'Total and Concurrency must be at least 1.' }
if ($Concurrency -gt $Total) { $Concurrency = $Total }
$BaseUrl = $BaseUrl.TrimEnd('/')

$adminPassword = $env:PAYWATCH_ADMIN_PASSWORD
if (-not $adminPassword) { throw 'Set the environment variable PAYWATCH_ADMIN_PASSWORD (the admin password from infra/.env) first.' }
try {
    $loginJson = @{ username = 'admin'; password = $adminPassword } | ConvertTo-Json -Compress
    $Token = (Invoke-RestMethod -Uri "$BaseUrl/api/v1/auth/login" -Method Post -ContentType 'application/json' -Body $loginJson -TimeoutSec 10).token
} catch {
    throw "Login as admin failed at $BaseUrl : $($_.Exception.Message). Is PAYWATCH_ADMIN_PASSWORD the value banking-service was started with?"
}

function Get-Balance([string]$account) {
    (Invoke-RestMethod -Uri "$BaseUrl/api/v1/accounts/$account" -Method Get -Headers @{ Authorization = "Bearer $Token" } -TimeoutSec 10).balance
}

# .NET Framework allows only 2 connections per host by default, which would silently cap the concurrency
[System.Net.ServicePointManager]::Expect100Continue = $false
[System.Net.ServicePointManager]::DefaultConnectionLimit = [Math]::Max(10, $Concurrency * 2)
[System.Net.ServicePointManager]::FindServicePoint([Uri]$BaseUrl).ConnectionLimit = [Math]::Max(10, $Concurrency * 2)

Write-Host ''
Write-Host ("PayWatch load test: mode={0}, {1} transfers, concurrency {2}, {3} <-> {4}, amount {5}" -f $Mode, $Total, $Concurrency, $PairA, $PairB, $Amount)

try {
    $balanceABefore = Get-Balance $PairA
    $balanceBBefore = Get-Balance $PairB
} catch {
    throw "Cannot read $PairA / $PairB from $BaseUrl : $($_.Exception.Message). Is banking-service running and do both accounts exist?"
}
Write-Host ("Balances before: {0}={1}  {2}={3}  sum={4}" -f $PairA, $balanceABefore, $PairB, $balanceBBefore, ($balanceABefore + $balanceBBefore))

# ---- the work each runspace does ----
$worker = {
    param($jobs, $results, $baseUrl, $timeoutSec, $mode, $a, $b, $amountText, $token)
    Add-Type -AssemblyName System.Net.Http
    $handler = New-Object System.Net.Http.HttpClientHandler
    $handler.UseProxy = $false
    $client = New-Object System.Net.Http.HttpClient($handler)
    $client.Timeout = [TimeSpan]::FromSeconds($timeoutSec)
    $url = $baseUrl + '/api/v1/transfers'
    $n = 0
    while ($jobs.TryDequeue([ref]$n)) {
        if ($mode -eq 'mixed' -and ($n % 2) -eq 0) { $from = $b; $to = $a } else { $from = $a; $to = $b }
        $json = '{"fromAccount":"' + $from + '","toAccount":"' + $to + '","amount":' + $amountText + '}'
        $request = New-Object System.Net.Http.HttpRequestMessage([System.Net.Http.HttpMethod]::Post, $url)
        $request.Content = New-Object System.Net.Http.StringContent($json, [System.Text.Encoding]::UTF8, 'application/json')
        [void]$request.Headers.TryAddWithoutValidation('Authorization', "Bearer $token")
        [void]$request.Headers.TryAddWithoutValidation('Idempotency-Key', [guid]::NewGuid().ToString())
        [void]$request.Headers.TryAddWithoutValidation('X-Correlation-Id', "load-$n")

        $status = 0
        $note = ''
        $watch = [System.Diagnostics.Stopwatch]::StartNew()
        try {
            $response = $client.SendAsync($request).GetAwaiter().GetResult()
            $status = [int]$response.StatusCode
            $body = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
            if ($status -ne 201) {
                if ($body -match '"detail":"([^"]*)"') { $note = $Matches[1] }
                elseif ($body.Length -gt 120) { $note = $body.Substring(0, 120) }
                else { $note = $body }
            }
            $response.Dispose()
        } catch {
            $inner = $_.Exception.GetBaseException()
            if ($inner -is [System.Threading.Tasks.TaskCanceledException]) { $note = 'timeout (no answer in time)' }
            else { $note = $inner.Message }
        }
        $watch.Stop()
        $results.Enqueue([pscustomobject]@{
            N = $n; Status = $status; Ms = $watch.Elapsed.TotalMilliseconds; Note = $note
            EndTicks = [DateTime]::UtcNow.Ticks
        })
        $request.Dispose()
    }
    $client.Dispose()
}

$jobs = New-Object 'System.Collections.Concurrent.ConcurrentQueue[int]'
1..$Total | ForEach-Object { $jobs.Enqueue($_) }
$results = New-Object 'System.Collections.Concurrent.ConcurrentQueue[object]'
$amountText = $Amount.ToString([System.Globalization.CultureInfo]::InvariantCulture)

$pool = [runspacefactory]::CreateRunspacePool(1, $Concurrency)
$pool.Open()
$workers = @()
$startTicks = [DateTime]::UtcNow.Ticks
for ($i = 0; $i -lt $Concurrency; $i++) {
    $ps = [powershell]::Create()
    $ps.RunspacePool = $pool
    [void]$ps.AddScript($worker).AddArgument($jobs).AddArgument($results).AddArgument($BaseUrl).AddArgument($TimeoutSec).AddArgument($Mode).AddArgument($PairA).AddArgument($PairB).AddArgument($amountText).AddArgument($Token)
    $workers += [pscustomobject]@{ Shell = $ps; Handle = $ps.BeginInvoke() }
}

while (@($workers | Where-Object { -not $_.Handle.IsCompleted }).Count -gt 0) {
    Write-Progress -Activity 'Sending transfers' -Status ("{0} of {1} done" -f $results.Count, $Total) -PercentComplete ([Math]::Min(100, [int](100 * $results.Count / $Total)))
    Start-Sleep -Milliseconds 100
}
Write-Progress -Activity 'Sending transfers' -Completed

foreach ($w in $workers) {
    try { $w.Shell.EndInvoke($w.Handle) } catch { Write-Warning "A worker failed: $($_.Exception.Message)" }
    $w.Shell.Dispose()
}
$pool.Close()
$pool.Dispose()

$all = @($results.ToArray())
if ($all.Count -eq 0) { throw 'No results were recorded.' }
$endTicks = ($all | Measure-Object -Property EndTicks -Maximum).Maximum
$durationSec = ($endTicks - $startTicks) / [double][TimeSpan]::TicksPerSecond

# ---- numbers ----
$created = @($all | Where-Object { $_.Status -eq 201 })
$client4xx = @($all | Where-Object { $_.Status -ge 400 -and $_.Status -lt 500 })
$server5xx = @($all | Where-Object { $_.Status -ge 500 })
$noAnswer = @($all | Where-Object { $_.Status -eq 0 })
$other = @($all | Where-Object { $_.Status -ne 0 -and $_.Status -ne 201 -and ($_.Status -lt 400) })

function Get-Percentile([double[]]$sorted, [double]$p) {
    if ($sorted.Count -eq 0) { return [double]::NaN }
    $index = [int][Math]::Ceiling($p / 100.0 * $sorted.Count) - 1
    $sorted[[Math]::Max(0, [Math]::Min($sorted.Count - 1, $index))]
}

# latency of every request that got an HTTP answer (timeouts and refused connections are not included)
$latencies = [double[]]@($all | Where-Object { $_.Status -ne 0 } | ForEach-Object { $_.Ms })
[Array]::Sort($latencies)

Write-Host ''
Write-Host '=== Results ==='
Write-Host ("  201 Created              : {0}" -f $created.Count)
Write-Host ("  4xx                      : {0}" -f $client4xx.Count)
foreach ($g in ($client4xx | Group-Object Status | Sort-Object Name)) { Write-Host ("      HTTP {0}: {1}" -f $g.Name, $g.Count) }
Write-Host ("  5xx                      : {0}" -f $server5xx.Count)
foreach ($g in ($server5xx | Group-Object Status | Sort-Object Name)) { Write-Host ("      HTTP {0}: {1}" -f $g.Name, $g.Count) }
Write-Host ("  No answer / errors       : {0}   (timeout, connection refused ...)" -f $noAnswer.Count)
if ($other.Count -gt 0) { Write-Host ("  Other (1xx-3xx)          : {0}" -f $other.Count) }

Write-Host ''
Write-Host ("Throughput : {0:N1} requests/s, {1:N1} completed transfers/s" -f ($all.Count / $durationSec), ($created.Count / $durationSec))
if ($latencies.Count -gt 0) {
    Write-Host ("Latency ms : p50={0:N0}  p95={1:N0}  p99={2:N0}  max={3:N0}   (requests that got an answer)" -f (Get-Percentile $latencies 50), (Get-Percentile $latencies 95), (Get-Percentile $latencies 99), $latencies[$latencies.Count - 1])
}
Write-Host ("Duration   : {0:N2} s" -f $durationSec)

# up to 5 different problems, with an example correlation id to look up
$problems = @($all | Where-Object { $_.Status -ne 201 } | Group-Object { "{0} {1}" -f $_.Status, $_.Note } | Sort-Object Count -Descending | Select-Object -First 5)
if ($problems.Count -gt 0) {
    Write-Host ''
    Write-Host 'Problems seen (status, message, count, example id):'
    foreach ($g in $problems) {
        Write-Host ("  {0}  x{1}  e.g. load-{2}" -f $g.Name, $g.Count, $g.Group[0].N)
    }
}

try {
    $balanceAAfter = Get-Balance $PairA
    $balanceBAfter = Get-Balance $PairB
    Write-Host ''
    Write-Host ("Balances after : {0}={1}  {2}={3}  sum={4}" -f $PairA, $balanceAAfter, $PairB, $balanceBAfter, ($balanceAAfter + $balanceBAfter))
    $sumDelta = ($balanceAAfter + $balanceBAfter) - ($balanceABefore + $balanceBBefore)
    if ($sumDelta -eq 0) { Write-Host 'Sum of the two accounts is unchanged (expected).' }
    else { Write-Host ("WARNING: the sum changed by {0}. Other transfers may have run at the same time, or money was lost. Run scripts\verify-after-load.sql." -f $sumDelta) -ForegroundColor Yellow }
} catch {
    Write-Warning "Could not read the balances after the run: $($_.Exception.Message)"
}

Write-Host ''
Write-Host 'Next: run scripts\verify-after-load.sql in DBeaver (see docs\load-testing.md).'
