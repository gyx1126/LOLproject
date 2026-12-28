# Run with Windows PowerShell. These tests never start real services or open a browser.
$ErrorActionPreference = 'Stop'
. (Join-Path (Split-Path $PSScriptRoot) 'start-all.ps1')

function Assert-Startup($condition, $reason) {
    if (!$condition) { throw $reason }
}

function Test-StartupPlan($java, $ai, $expected, $failure = '') {
    $states = @{ 8080 = $java; 18081 = $ai }
    $calls = [Collections.Generic.List[string]]::new()
    $web = $web.Clone()
    $model = $model.Clone()
    function Get-ReplayState($service) { $states[$service.Port] }
    function Start-Sleep {}
    function Start-ReplayService($service) {
        $calls.Add($service.Script)
        if ($failure -ne 'exit') { $states[$service.Port] = 'Ready' }
        return @{ HasExited = $failure -eq 'exit' }
    }
    function Open-ReplayPage($url) {
        Assert-Startup ($states[8080] -eq 'Ready' -and $states[18081] -eq 'Ready') 'Opened too early'
        $calls.Add($url)
    }
    $message = ''
    try { Invoke-ReplayStartup } catch { $message = $_.Exception.Message }
    if ($failure) {
        Assert-Startup ($message -match $failure.Replace('exit','start-model.cmd')) "Unexpected failure: $message"
    } else { Assert-Startup (!$message) $message }
    Assert-Startup (($calls -join ',') -eq $expected) "Unexpected sequence: $calls"
}

$page = 'http://127.0.0.1:8080/'
Test-StartupPlan Free Free "start.cmd,start-model.cmd,$page"
Test-StartupPlan Ready Free "start-model.cmd,$page"
Test-StartupPlan Free Ready "start.cmd,$page"
Test-StartupPlan Ready Ready $page
Test-StartupPlan Busy Free '' '8080'
Test-StartupPlan Free Busy '' '18081'
Test-StartupPlan Ready Free 'start-model.cmd' 'exit'
'PASS: cold start, partial startup, reuse, conflicts and failed startup'
