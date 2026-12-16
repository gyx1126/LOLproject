$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$guide = Get-Content -LiteralPath (Join-Path $root 'codex.md') -Raw -Encoding utf8
foreach ($path in @('agents.md', 'docs/需求.md', 'docs/技术.md', 'docs/设计.md', 'docs/步骤.md', '开发日志/', 'README.md')) {
    if (-not $guide.Contains("]($path)") -or -not (Test-Path -LiteralPath (Join-Path $root $path))) {
        throw "缺少文档或入口链接 $path"
    }
}
$logs = @(Get-ChildItem -LiteralPath (Join-Path $root '开发日志') -Filter '*.md' -File)
if ($logs.Count -eq 0) { throw '缺少首份日志' }
foreach ($log in $logs) {
    $content = Get-Content -LiteralPath $log.FullName -Raw -Encoding utf8
    if ($log.BaseName -notmatch '^\d{4}-\d{2}-\d{2}$' -or $content -notmatch '(?m)^## 完成事项\s*$' -or $content -notmatch '(?m)^## 待办事项\s*$') {
        throw "日志缺少日期或必要栏目 $($log.Name)"
    }
}
'文档入口与每日记录检查通过'
