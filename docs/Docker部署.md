# 08-A 本机 Docker 部署

在 Linux 或 WSL 的项目根目录执行。需要可用的 Docker Engine、Compose v2、Buildx、POSIX sh 和 od。先用 `docker info` 确认引擎正在运行。首次构建会访问镜像仓库、Ubuntu 软件源和 Maven Central。源码与构建上下文不需要个人录像、模型或本机 Maven 仓库。

| 模式 | 启动 | 停止并保留数据 |
| --- | --- | --- |
| SQLite | `sh deploy.sh lite` | `sh deploy.sh lite down` |
| MySQL、Redis、RabbitMQ | `sh deploy.sh full` | `sh deploy.sh full down` |

浏览器打开 http://127.0.0.1:18080/ 。两个模式默认共用网页端口，先停再切换。并行运行可用 `REPLAY_PORT=18082 sh deploy.sh full`。本机原有 start.cmd 仍使用 8080。容器只发布回环网页端口，不要将未鉴权应用暴露到公网。

## 数据和凭据

- 两种模式固定使用不同 Compose 项目名。轻量版持久化 /app/data，包含录像、SQLite 和结果。完整版另有 MySQL 与 RabbitMQ 卷，Redis 仅做可丢弃缓存。不会自动挂载或迁移宿主机 data。相同视频在两个模式中需要分别导入。
- 完整版首次启动生成 .env.full，后续复用。请单独备份并保护此文件，勿分享 docker compose config 的展开内容。已有数据库和队列不会因编辑环境变量自动修改密码。避免外部同名环境变量覆盖。WSL 挂载的 Windows 文件权限还取决于宿主机 ACL。
- 停止使用上述 down 命令，切勿追加 -v。删除卷会丢失数据。改动应用前备份卷。保持卷名和项目名，升级后复验原编号。
- 完整模式指后端服务组合。模型权重和 Windows llama.cpp 运行器不进镜像，容器不连接宿主机的回环模型。依赖模型的分析可能无法生成报告，需完整视觉能力时沿用 Windows start-all.cmd。

## 排查

使用 `sh deploy.sh full ps` 和 `sh deploy.sh full logs` 查看服务，轻量版将 full 换成 lite。应用健康检查查询录像列表，能探测 Web 和目录数据库。完整版启动需 MySQL 应用账号查询、Redis PING 和 RabbitMQ 端口检查通过。健康不代表 FFmpeg、消息消费或 AI 正常。异常退出按 unless-stopped 重启，单纯 unhealthy 不会触发自动重启。WSL 未启用 systemd 时需自行启动 Docker 引擎。

## 验收

在有 Python 3、curl 的 Linux 或 WSL 运行 `python3 tests/docker-smoke.py "/path/to/clip.mp4"`。使用大于 10 秒的 MP4 和空闲的 18768 端口。脚本创建随机命名的临时项目，检查健康、导入和 9600 ms 抽帧，删除容器后在原卷重建，比对 PNG、任务状态及去重结果。还检查完整模式队列和缓存。结束仅清理随机测试项目的卷。

## 2027-01-02 实测

Windows 上的 Ubuntu 22.04 WSL2，Docker Engine 29.1.3、Compose 2.40.3、Buildx 0.30.1。首次拉取 Docker Hub 镜像用了临时本地代理，未写入项目。WSL 直连受限时需自行配置可用的镜像网络。未启用 systemd 的 WSL 如无法连接引擎，可在单独的 Ubuntu 终端运行 sudo dockerd 并保留窗口，在另一终端执行 sudo sh deploy.sh lite 或 sudo sh deploy.sh full。无需为 Windows 的 start.cmd 启动 Docker。

通过脚本用随机项目名、临时凭据路径和测试端口 18768 分别启动两种模式。使用 2880×1800 的 P7 录像。两组均通过健康检查和首页访问，9600 ms 抽帧成功。另一次 8400 ms 请求返回 QUEUED 后向应用容器发送 SIGKILL，重新启动后以原任务编号查到 SUCCEEDED。无法确定信号到达时解码是否已经开始。随后 down 再 up，原录像可用、任务状态保留、重复导入命中，PNG 字节一致，两组 SHA-256 均为 b168f391a15d14639bdaa1683633e8a58e148fb666562f9f0d7b9d6f9e08a629。完整版还验证了报告查询后的 Redis 键和 RabbitMQ 任务队列。测试结束移除了临时测试卷。

面试可演示服务名与容器回环地址的区别、数据库健康检查、进程恢复和持久卷边界。未测试跨机部署、生产高可用或容器内大模型。原本机启动在隔离目录和 18775 端口返回 HTTP 200。
