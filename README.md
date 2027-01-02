<div align="center">

# League-Replay-Agent

**英雄联盟上单录像复盘助手**

导入一局录像，找到掉血片段，点击报告中的时间戳回到受击现场。

![Java](https://img.shields.io/badge/Java-21-ED8B00)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.5-6DB33F)
![LangChain4j](https://img.shields.io/badge/AI-LangChain4j-167E87)
![Local](https://img.shields.io/badge/Local-Windows-2563EB)
[![MIT](https://img.shields.io/badge/License-MIT-475569)](LICENSE)

[项目预览](#项目预览) · [快速启动](#快速启动) · [系统流程](#系统流程) · [实测结果](#实测结果) · [使用手册](docs/使用手册.md)

</div>

## 项目预览

在浏览器回看自己的 MP4，选择一次换血或扫描整局。录像、截图与报告保存在本机，无需云端 API 密钥。

> **一次真实的训练模式复盘** · 玩家视角 2880 × 1800
>
> **00:08.400 → 00:10.000**　检查连续 9 帧的血条与小兵弹道。<br>
> **00:09.600**　疑似小兵攻击。点击「疑似命中」可跳回这一帧。<br>
> **证据边界**　画面支持小兵可能参与攻击，无法确认每次伤害的来源。

| 想做什么 | 在页面上怎么操作 |
| --- | --- |
| 找到一整局中值得回看的片段 | 导入录像，点击「生成整局报告」，跟随实时进度查看候选片段 |
| 分析一次换血 | 拖到受击前，点击「从当前时间自动复盘」，查看血量变化和时间戳 |
| 核对建议依据 | 填写英雄、版本和复盘关注点，查看引用。证据不足时显示未知 |
| 继续上次复盘 | 从历史列表打开录像，按英雄、日期或伤害来源查报告 |

## 快速启动

### Docker 快速体验（可选）

已有 Docker Engine、Compose v2 和 Buildx 的 Linux / WSL 用户，在项目根目录执行以下任一命令。镜像内提供 Java、FFmpeg 和前端，首次构建需要联网。

| 部署方式 | 一键启动 | 停止并保留数据 |
| --- | --- | --- |
| 轻量版 · SQLite | `sh deploy.sh lite` | `sh deploy.sh lite down` |
| 完整后端 · MySQL + Redis + RabbitMQ | `sh deploy.sh full` | `sh deploy.sh full down` |

健康检查通过后打开 [本地容器页面](http://127.0.0.1:18080/)。两种模式默认使用同一端口，切换前请先停止当前模式。数据卷相互独立，不读取宿主机录像库。完整版首次启动会生成本地凭据文件 `.env.full`，请勿上传或删除。视觉大模型不随容器启动，需要时使用下方 Windows 模型模式。详见 [Docker 部署与验收](docs/Docker部署.md)。

**原有 Windows 用法保持不变。** 不使用 Docker 时按以下步骤操作。

### 1. 准备 Windows 环境

安装 **JDK 21、Maven 3.9 和 [FFmpeg](https://ffmpeg.org/download.html)**，加入 PATH。打开新的 PowerShell，确认以下命令能显示版本。

```powershell
java -version
mvn -version
ffmpeg -version
```

### 2. 下载并运行

[下载 ZIP](https://github.com/gyx1126/League-Replay-Agent/archive/refs/heads/main.zip) 并解压，双击根目录的 **`start.cmd`**。安装了 Git 也可以执行以下命令。

```powershell
git clone https://github.com/gyx1126/League-Replay-Agent.git
cd League-Replay-Agent
.\start.cmd
```

首次构建需要联网下载 Maven 依赖。看到 `Started ReplayApplication` 后保留窗口，打开 **[http://127.0.0.1:8080](http://127.0.0.1:8080/)**。前端随 Java 服务一起启动，SQLite 自动建库，无需安装 Node.js、MySQL、Redis 或 RabbitMQ。

### 3. 试一段录像

推荐先用 H.264 MP4，单文件最大 4 GB。点击「导入」，播放后点击「提取当前画面」。页面显示带时间戳的 PNG 即表示基础链路正常。导入会在 `data/replays/` 保存副本，请预留磁盘空间。

<details>
<summary><strong>可选 · 启用本地视觉模型和完整 AI 复盘</strong></summary>

基础模式支持播放、抽帧、血条识别与规则分析。需要模型判断的片段在模型离线时可能无法生成报告。按[模型与运行器下载说明](docs/本地视觉验证.md)准备下列文件，保留运行器依赖的 DLL。模型、运行器和个人录像不随源码分发。

```text
.local-tools/vision-eval/
├── runtime/llama-server.exe
├── Qwen3VL-2B-Instruct-Q4_K_M.gguf
└── mmproj-Qwen3VL-2B-Instruct-Q8_0.gguf
```

双击 `start-all.cmd` 启动服务与模型并打开浏览器。模型端口为 18081。默认按固定流程复盘，[可控 Agent Loop](docs/AgentLoop.md) 需要单独开启。

</details>

## 系统流程

```mermaid
flowchart LR
  A[导入 MP4] --> B[本地录像库]
  B --> C[后台任务与断点恢复]
  C --> D[FFmpeg 自适应抽帧]
  D --> E[血条与弹道复核]
  E --> F{证据是否足够}
  F -->|是| G[检索知识与引用]
  F -->|否| H[标记未知]
  G --> I[历史报告与原片跳转]
  H --> I
  C -. SSE 进度 .-> J[浏览器]
```

| 模块 | 默认实现 | 可选扩展 |
| --- | --- | --- |
| 页面与接口 | HTML、JavaScript、Spring Boot、SSE | 推送失败自动回退轮询 |
| 视频与任务 | FFmpeg、SQLite、数据库任务队列 | [MySQL](docs/任务库迁移.md)、[RabbitMQ 多 Worker](docs/RabbitMQ队列.md) |
| 证据与建议 | 视觉规则、BGE、BM25、重排 | LangChain4j、Qwen3-VL、受限工具调用 |
| 报告 | 本地持久化、分页与筛选 | [Redis 查询缓存](docs/Redis缓存评测.md) |

## 实测结果

| 实验 | 结果 |
| --- | --- |
| [20 个页面同时观察一个任务](docs/SSE评测.md) | 进度请求从 220 次降至 20 次，Java 峰值工作集增加约 33 MiB |
| [38 道建议评测题](docs/建议评测.md) | 28 道可答题均命中，10 道应拒答题均拒答。题集由项目内部编写 |
| [伤害来源识别](docs/AgentLoop.md) | 21 个明确来源窗口中判对 6 个，15 个未知。额外补帧未提高准确率，Loop 默认关闭 |

目前主要验证了 1152 × 720 回放和 2880 × 1800 玩家视角。其他布局、遮挡和混合伤害可能无法识别。项目用于赛后回看，不提供实时对局辅助。

## 常见问题

- **启动窗口一直不退出？** 服务运行时需保持窗口打开，停止时按 Ctrl+C。
- **8080 已被占用？** 先打开本地页面检查是否已经启动，避免重复运行。
- **可以播放但不能抽帧？** 确认 `ffmpeg -version` 可用，或将 `REPLAY_FFMPEG` 设为可执行文件完整路径。

## 开发与贡献

Java 代码位于 `src/main/java/`，页面在 `src/main/resources/static/`，测试在 `src/test/` 和 `tests/`。提交前运行 `mvn test`，页面改动另运行 `node --test tests/*.test.mjs`。反馈问题时请提供系统、录像分辨率、复现步骤和脱敏日志，请勿提交私人录像或密钥。

[完整使用手册](docs/使用手册.md) · [架构与路线图](docs/架构审查与路线图.md) · [开发步骤](docs/步骤.md) · [提交问题](https://github.com/gyx1126/League-Replay-Agent/issues)

由 [gyx1126](https://github.com/gyx1126) 维护，项目代码采用 [MIT 许可证](LICENSE)。第三方模型、工具及游戏素材遵循各自的许可。
