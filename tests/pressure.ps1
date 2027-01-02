param(
    [Parameter(Mandatory)][string]$Jar,
    [Parameter(Mandatory)][string]$Video
)
# Windows PowerShell 7. Isolated SQLite. Run with no other FFmpeg activity.
$ErrorActionPreference='Stop'
Set-Location (Split-Path $PSScriptRoot)
if (Get-NetTCPConnection -LocalPort 18764 -State Listen -ErrorAction SilentlyContinue) { throw 'test port busy' }
$d="data/pressure-"+[guid]::NewGuid().ToString('N').Substring(0,8)
Write-Output $d
New-Item -ItemType Directory "$d/replays"|Out-Null
Copy-Item -LiteralPath $Jar -Destination "$d/app.jar"
$p=Start-Process .local-tools/jdk/bin/java.exe -ArgumentList @('-jar',"$d/app.jar",'--replay.store=sqlite','--server.port=18764',"--replay.directory=$d/replays") -WindowStyle Hidden -PassThru -RedirectStandardOutput "$d/out.log" -RedirectStandardError "$d/err.log"
try{
$api='http://127.0.0.1:18764/api'
for($i=0;$i -lt 60;$i++){if($p.HasExited){throw 'startup failed'};if(Select-String 'Started ReplayApplication' "$d/out.log" -Quiet){break};Start-Sleep 1}

if (!(Select-String 'Started ReplayApplication' "$d/out.log" -Quiet)){throw 'startup timeout'}
$v=Invoke-RestMethod -NoProxy -Method Post "$api/replays" -Form @{video=(Get-Item -LiteralPath $Video)}
if(Get-Process ffmpeg -ErrorAction SilentlyContinue){throw 'busy'}
$p.Refresh()
$cpu=$p.TotalProcessorTime.TotalSeconds
$watch=[Diagnostics.Stopwatch]::StartNew()
$n=Start-Process node -WindowStyle Hidden -PassThru -ArgumentList @('tests/pressure.mjs',$v.id) -RedirectStandardOutput "$d/result.json" -RedirectStandardError "$d/node.log"
try {
$peak=0;$native=@{};$max=0
while(!$n.HasExited){
$p.Refresh()
$bytes=$p.WorkingSet64
$children=@(Get-Process ffmpeg -ErrorAction SilentlyContinue)
$max=[Math]::Max($max,$children.Count)
foreach($child in $children){try{$bytes+=$child.WorkingSet64;$native[$child.Id]=$child.TotalProcessorTime.TotalSeconds}catch{}}
$peak=[Math]::Max([long]$peak,[long]$bytes)
Start-Sleep -Milliseconds 40
}
$p.Refresh()
$elapsed=$watch.Elapsed.TotalSeconds
$java=$p.TotalProcessorTime.TotalSeconds-$cpu
$ff=($native.Values|Measure-Object -Sum).Sum
"java=$java ff=$ff peakMiB=$($peak/1MB) ffpeak=$max cpuPct=$(100*($java+$ff)/$elapsed/[Environment]::ProcessorCount) cores=$([Environment]::ProcessorCount) seconds=$elapsed"|Tee-Object "$d/cpu.txt"
Get-Content "$d/result.json","$d/node.log"
if($n.ExitCode){throw 'node'}
 } finally { if (!$n.HasExited) { $n.Kill(); $n.WaitForExit() } }
}finally{if(!$p.HasExited){$p.Kill();$p.WaitForExit()}}
