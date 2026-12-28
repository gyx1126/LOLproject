$ErrorActionPreference = 'Stop'
$project = $PSScriptRoot
$web = @{ Name = 'Java 后端'; Port = 8080; Script = 'start.cmd' }
$model = @{ Name = 'AI 模型'; Port = 18081; Script = 'start-model.cmd' }

function Get-LocalResponse($url) {
    $request = [Net.WebRequest]::Create($url)
    $request.Proxy = $null
    $request.AllowAutoRedirect = $false
    $request.Timeout = 2000
    $request.ReadWriteTimeout = 2000
    $response = $null
    try {
        $response = $request.GetResponse()
        if ([int]$response.StatusCode -ne 200) { return $null }
        $reader = [IO.StreamReader]::new($response.GetResponseStream())
        try { return $reader.ReadToEnd() } finally { $reader.Dispose() }
    } catch [Net.WebException] {
        if ($_.Exception.Response) { $_.Exception.Response.Dispose() }
        return $null
    } finally {
        if ($response) { $response.Dispose() }
    }
}

function Get-ReplayState($service) {
    $port = $service.Port
    $listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
    if ($port -notin $listeners.Port) { return 'Free' }
    $url = "http://127.0.0.1:$port"
    if ($service.Script -eq 'start.cmd') {
        $html = Get-LocalResponse "$url/"
        if ($html -like '*id="video-file"*' -and $html -like '*src="/replay.js"*' -and
            $html -like '*id="damage-button"*') { return 'Ready' }
    } else {
        try {
            $health = Get-LocalResponse "$url/health" | ConvertFrom-Json
            if ($health.status -eq 'ok') {
                $models = Get-LocalResponse "$url/v1/models" | ConvertFrom-Json
                if ($models.data.id -contains 'local-vision') { return 'Ready' }
            }
        } catch { return 'Busy' }
    }
    return 'Busy'
}

function Start-ReplayService($service) {
    # Keep the consoles available for Ctrl+C without covering the browser.
    Start-Process -FilePath $env:ComSpec -ArgumentList '/d','/c',$service.Script -WorkingDirectory $project -WindowStyle Minimized -PassThru
}

function Open-ReplayPage($url) {
    Start-Process -FilePath $url
}

function Invoke-ReplayStartup {
    $mutex = [Threading.Mutex]::new($false, 'Local\LOLproject.Replay.Startup')
    $owns = $false
    try {
        try { $owns = $mutex.WaitOne(0) } catch [Threading.AbandonedMutexException] { $owns = $true }
        if (!$owns) { Write-Host '正在启动，请稍候。'; return }
        $pending = @()
        foreach ($service in @($web, $model)) {
            $state = Get-ReplayState $service
            # Allow a manually started server to finish binding/loading.
            for ($i = 0; $state -eq 'Busy' -and $i -lt 5; $i++) {
                Start-Sleep -Seconds 1
                $state = Get-ReplayState $service
            }
            if ($state -eq 'Busy') {
                throw "端口 $($service.Port) 已占用，无法确认是可用的$($service.Name)。请检查占用程序或稍后重试。"
            }
            if ($state -eq 'Ready') { Write-Host "$($service.Name) 已就绪，直接复用。" }
            else { $pending += $service }
        }
        foreach ($service in $pending) {
            Write-Host "正在启动$($service.Name)…"
            $service.Process = Start-ReplayService $service
        }
        $timer = [Diagnostics.Stopwatch]::StartNew()
        foreach ($service in @($web, $model)) {
            while ((Get-ReplayState $service) -ne 'Ready') {
                if (!$service.Process -or $service.Process.HasExited) {
                    throw "$($service.Name) 未能启动。请单独运行 $($service.Script) 查看错误，检查 README.md 中的环境要求。"
                }
                if ($timer.Elapsed.TotalSeconds -gt 180) {
                    throw "等待$($service.Name) 超时，请检查启动窗口。首次下载依赖可能耗时较长。"
                }
                Start-Sleep -Milliseconds 750
            }
        }
        $url = "http://127.0.0.1:$($web.Port)/"
        Write-Host "服务已就绪，正在打开 $url"
        Open-ReplayPage $url
    } finally {
        if ($owns) { $mutex.ReleaseMutex() }
        $mutex.Dispose()
    }
}

if ($MyInvocation.InvocationName -ne '.') {
    try { Invoke-ReplayStartup } catch { Write-Host $_.Exception.Message -ForegroundColor Red; exit 1 }
}
