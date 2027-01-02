$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$guide = Get-Content -LiteralPath (Join-Path $root 'codex.md') -Raw -Encoding utf8
foreach ($path in @('agents.md', 'docs/需求.md', 'docs/技术.md', 'docs/技术选型.md', 'docs/设计.md', 'docs/步骤.md', '开发日志/', 'README.md')) {
    if (-not $guide.Contains("]($path)") -or -not (Test-Path -LiteralPath (Join-Path $root $path))) {
        throw "缺少文档或入口链接 $path"
    }
}
foreach ($requirement in @('user.name', 'user.email', 'git remote get-url --push origin', 'https://github.com/gyx1126/League-Replay-Agent')) {
    if (-not $guide.Contains($requirement)) {
        throw "缺少 Git 提交和推送指引 $requirement"
    }
}
$readme = Get-Content -LiteralPath (Join-Path $root 'README.md') -Raw -Encoding utf8
if (-not $readme.Contains('[gyx1126](https://github.com/gyx1126)') -or -not $readme.Contains('](LICENSE)')) {
    throw 'README 缺少项目署名或许可证链接'
}
$license = Get-Content -LiteralPath (Join-Path $root 'LICENSE') -Raw -Encoding utf8
if ($license -notmatch '(?m)^MIT License\s*$' -or $license -notmatch '(?m)^Copyright \(c\) \d{4} gyx1126\s*$') {
    throw 'MIT 许可证缺少标题或版权署名'
}
$logs = @(Get-ChildItem -LiteralPath (Join-Path $root '开发日志') -Filter '*.md' -File)
if ($logs.Count -eq 0) { throw '缺少首份日志' }
foreach ($log in $logs) {
    $content = Get-Content -LiteralPath $log.FullName -Raw -Encoding utf8
    if ($log.BaseName -notmatch '^\d{4}-\d{2}-\d{2}$' -or $content -notmatch '(?m)^## 完成事项\s*$' -or $content -notmatch '(?m)^## 待办事项\s*$') {
        throw "日志缺少日期或必要栏目 $($log.Name)"
    }
}
$route = '架构审查与路线图.md'
$docs = Join-Path $root 'docs'
$plan = Get-Content -LiteralPath (Join-Path $docs $route) -Raw -Encoding utf8
$steps = Get-Content -LiteralPath (Join-Path $docs '步骤.md') -Raw -Encoding utf8
if (-not $guide.Contains("](docs/$route)") -or -not $readme.Contains("](docs/$route)") -or
    -not $steps.Contains("]($route)")) { throw '缺少架构路线图入口' }
foreach ($item in @('业务需求','架构演进','技术选型','求职价值','工程验证','过度设计检查')) {
    if (-not $guide.Contains("**$item**")) { throw "缺少主动审查要求 $item" }
}
foreach ($item in @('Java 后端','AI Agent','已实现能力与风险','验收标准','P0','P1','P2','暂缓理由')) {
    if (-not $plan.Contains($item)) { throw "路线图缺少 $item" }
}
foreach ($link in [regex]::Matches($plan, '\]\(([^)]+\.md)\)')) {
    $target = $link.Groups[1].Value
    if (-not (Test-Path -LiteralPath (Join-Path $docs $target) -PathType Leaf)) {
        throw "路线图链接无效 $target"
    }
}
if ([regex]::Matches($steps, '(?m)^\| 下一步 \|').Count -ne 1) { throw '开发步骤应明确一个下一步' }
'文档入口、架构路线与每日记录检查通过'
foreach ($item in @('https://github.com/gyx1126/League-Replay-Agent.git','start.cmd','start-all.cmd','http://127.0.0.1:8080','FFmpeg','docs/使用手册.md')) {
    if (!$readme.Contains($item)) { throw "快速启动缺少 $item" }
}
foreach ($page in @('README.md','docs/使用手册.md')) {
    $path = Join-Path $root $page
    foreach ($link in [regex]::Matches((Get-Content $path -Raw -Encoding utf8),'\]\((?!https?:|#)([^)]+)\)')) {
        if (!(Test-Path -LiteralPath (Join-Path (Split-Path $path) $link.Groups[1].Value))) { throw "无效链接 $link" }
    }
}
