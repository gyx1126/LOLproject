# 英雄联盟赛后录像复盘助手

当前版本支持在本地导入、播放、定位和抽取录像画面。第一阶段面向上单视角，后续会在播放器旁展示带时间戳的 AI 复盘建议。

项目作者与维护者为 [gyx1126](https://github.com/gyx1126)。

## 在 Windows 上运行

1. 在项目目录双击 `start.cmd`。启动时需要 Java 21 和 Maven 3.9。启动脚本优先使用项目内 `.local-tools` 中的工具，也可以使用系统已安装的工具。
2. 等终端显示应用已启动，再打开 [本地复盘页面](http://127.0.0.1:8080)。
3. 选择一个 MP4 录像，点击「导入」。录像可以直接播放，也可以输入 `05:40` 这样的录像时间再点击「跳转」。
4. 跳到想看的位置后，点击「提取当前画面」。页面显示排队或提取状态，任务完成后显示 PNG 和录像时间。抽帧期间可以继续回看录像。

后台任务与 PNG 结果存入本机 SQLite。服务重启会继续处理未完成任务。页面保持打开时，会在短暂断线后恢复查询。默认数据库位于 `data/replays/frame-jobs.sqlite3`。

对已验证的 1152×720 回放布局，PNG 下方显示血量分档、主画面兵线和小地图视野框的位置。证据不足的字段显示「未知」。[查看样片验收](docs/本地视觉验证.md)

建议录制 H.264 编码的 MP4。每个文件最大 4 GB。导入后会在项目的 `data/replays` 文件夹保存一份副本，该目录已从 Git 排除。初次构建需要下载 Java 项目的依赖。

抽帧需要本机安装 FFmpeg。程序优先读取 `.local-tools/ffmpeg/ffmpeg.exe`，也可以使用 PATH 中的 `ffmpeg`，或在启动前设置 `REPLAY_FFMPEG` 指定可执行文件路径。[下载 FFmpeg](https://ffmpeg.org/download.html)

## 开发与测试

后端使用 Java 21 和 Spring Boot，页面使用 HTML、CSS 和 JavaScript。服务仅监听本机地址 `127.0.0.1`。

系统已安装 Java 和 Maven 时，在项目根目录运行 `mvn test`。如果使用项目内的工具，在 PowerShell 执行以下命令。

```powershell
$env:JAVA_HOME = (Resolve-Path .\.local-tools\jdk).Path
& .\.local-tools\maven\bin\mvn.cmd "-Dmaven.repo.local=$PWD\.local-tools\m2" test
```

测试覆盖网页访问、录像上传、视频字节范围请求、文件大小限制、抽帧时间边界、队列和错误输入。恢复测试会强制终止正在执行任务的子进程，再核对恢复后的任务 ID 和结果数量。具备 FFmpeg 时，集成测试会生成红蓝两色的短视频并验证切换前后的抽帧结果。

## 许可证

项目源代码采用 [MIT 许可证](LICENSE)。
