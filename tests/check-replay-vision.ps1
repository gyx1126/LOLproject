param(
    [string] $FramesDirectory = 'data/validation-2026-12-18',
    [string[]] $LabelFiles = @('tests/fixtures/vision-holdout-2026-12-18.csv', 'tests/fixtures/vision-fresh-2026-12-18.csv')
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$portable = Join-Path $root '.local-tools/jdk/bin/java.exe'
$java = if (Test-Path -LiteralPath $portable) { $portable } else { 'java' }
$framesRoot = (Resolve-Path -LiteralPath $FramesDirectory).Path

foreach ($labelFile in $LabelFiles) {
    $samples = @(Import-Csv -LiteralPath $labelFile)
    if ($samples.Count -eq 0) { throw "画面标注为空 $labelFile" }
    $frames = foreach ($sample in $samples) { Join-Path $framesRoot "frame-$($sample.second).png" }
    $output = & $java -cp (Join-Path $root 'target/classes') local.lolproject.replay.vision.ReplayVisionCli @frames
    if ($LASTEXITCODE -ne 0) { throw "画面检查失败 $labelFile" }
    $actual = @($output | ConvertFrom-Csv)
    if ($actual.Count -ne $samples.Count) { throw "结果数量与标注不一致 $labelFile" }

    $observations = foreach ($i in 0..($samples.Count - 1)) {
        $sample = $samples[$i]
        $row = $actual[$i]
        if ($row.file -cne "frame-$($sample.second).png") { throw '结果文件顺序与标注不一致' }
        foreach ($field in @('health', 'wave', 'camera')) {
            $expected = $sample.$field
            $value = $row.$field
            $classification = if ($value -ceq $expected) { 'match' }
            elseif ($value -ceq 'unknown') { 'unknown' }
            elseif ($field -eq 'wave' -and (
                ($value -ceq 'blue_visible' -and $expected -in @('blue', 'both')) -or
                ($value -ceq 'red_visible' -and $expected -in @('red', 'both'))
            )) { 'partial' }
            else { 'error' }
            [pscustomobject]@{ Seconds=$sample.second; Field=$field; Expected=$expected; Actual=$value; Result=$classification }
        }
    }
    $observations | Format-Table -AutoSize
    $counts = $observations | Group-Object Result | ForEach-Object { "$($_.Name)=$($_.Count)" }
    "$(Split-Path -Leaf $labelFile) $($counts -join ', ')"
    if ($observations.Result -contains 'error') { throw '存在与画面标注冲突的肯定判断' }
}
