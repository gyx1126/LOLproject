# 可选 RabbitMQ 抽帧队列

单机默认使用数据库队列。数据库可以直接在事务里领取任务，运行依赖少。多 Worker 需要控制每个消费者手中未确认的任务数、独立查看积压和隔离死信时，可以启用 RabbitMQ。它增加了服务维护、确认往返和 Outbox 扫描开销。本次测试中单机最快的是双 Worker 数据库队列。

## 启用与回退

先按[任务库迁移](任务库迁移.md)备份、配置 MySQL 并验证原队列。停止全部 Java 实例，保留同一终端中的数据库连接变量。准备本机 RabbitMQ 服务及有权在默认虚拟主机声明、读写下述队列和交换机的专用账号。启动脚本不会安装或启动 RabbitMQ。按实际账号修改下例。

```powershell
$env:REPLAY_STORE = 'mysql'
$env:REPLAY_RABBIT_ENABLED = 'true'
$env:REPLAY_RABBIT_PORT = '5672'
$env:REPLAY_RABBIT_USER = 'replay_app'
$env:REPLAY_RABBIT_PASSWORD = (Get-Credential -UserName $env:REPLAY_RABBIT_USER -Message '本机 RabbitMQ').GetNetworkCredential().Password
$env:REPLAY_RABBIT_QUEUE = 'lol.frames'
$env:REPLAY_RABBIT_CONSUMERS = '2'
$env:REPLAY_RABBIT_PREFETCH = '1'
.\start-all.cmd
```

仅连 127.0.0.1。每个数据库独占一个队列名，同库所有进程共享队列和录像目录。确认日志出现 `RabbitMQ consumers=2 prefetch=1`。每进程默认 1 个消费者，可设 1 至 4。每消费者预取 1 至 9，默认 1。内存紧张时保持单消费者。沿用最多 9 个待处理及执行中任务的限制。仅后台抽帧使用消息队列，模型推理沿用原流程。

连接中断时任务留在 MySQL，后台每隔约 1.5 秒尝试重连。检查端口、权限和同名队列的声明参数。需要回退时停掉全部 Java 实例，在相同 MySQL 配置下设置 `$env:REPLAY_RABBIT_ENABLED='false'` 再启动。数据库队列可接管待处理和租约到期的任务。保留原库、Outbox 和消息队列，重新启用时旧投递会校验事件 ID。切换队列无需切换数据库。

## 可靠性边界

1. MysqlFrameJobStore 在同一事务写任务和 frame_outbox。FrameOutbox 用行锁及 SKIP LOCKED 预留 10 秒，事务外发消息。每两秒补查旧任务和租约过期的任务。RabbitMQ 初始租期 15 秒，解码期间每 5 秒尝试续租，详见[双进程故障演练](双进程故障演练.md)。
2. RabbitFrames 用 Java 客户端、持久队列和持久消息，只发送任务 ID 和事件 ID。mandatory 退回、否定确认或 4 秒确认超时均保留待投记录。已确认但 60 秒未领取可再次投递。
3. 每消费者独占通道。领取时锁定任务并匹配活动事件，提交结果时校验租约令牌。处理完成或确认重复后手动 ACK，数据库异常关闭连接让未确认消息重投。故障恢复可能重复执行解码，旧令牌不能覆盖新结果。
4. 暂时性错误分别等 0.5 秒和 2 秒，最多尝试 3 次。永久错误直接失败。最终失败和死信通知同事务保存，发布确认后清理通知。格式错误直接拒收。默认交换机 lol.frames.dlx 将死信投至 lol.frames.dead。死信可能重复，按事件 ID 核对，任务状态以数据库为准。从页面重试，单独管理死信留存，避免无限积累。

## 2027-01-01 本机抽帧实测

隔离 MySQL 和临时 RabbitMQ 3.9.13。三段 2880×1800 训练录像，每段取第 1、3、5、7、9、11 秒。每轮两批各 9 帧，统计提交到全部成功的总时间，20 毫秒轮询，不含 HTTP、模型和校验。每组换序测三轮，每轮空库。数据库双 Worker 在同一 JVM 开两个独立处理器，RabbitMQ 双消费者共用连接、各自使用独立通道。

| 方案 | 三轮总耗时（秒） | 中位秒数 | 中位吞吐量（帧/秒） |
| --- | --- | ---: | ---: |
| 数据库单 Worker | 9.898 / 9.760 / 9.810 | 9.810 | 1.835 |
| RabbitMQ 单消费者预取 1 | 10.059 / 10.104 / 10.024 | 10.059 | 1.789 |
| 数据库双 Worker | 6.046 / 6.022 / 6.008 | 6.022 | 2.989 |
| RabbitMQ 双消费者预取 1 | 6.083 / 6.252 / 6.108 | 6.108 | 2.947 |
| RabbitMQ 双消费者预取 4 | 6.169 / 6.291 / 6.101 | 6.169 | 2.918 |

15 轮共 270 帧，各轮按相同顺序计算的 PNG 合并摘要一致。双消费者预取 1 的中位吞吐量比单消费者高约 65%，预取 4 未带来稳定收益。建议资源充足的本机先用 2 和 1。样本短且受磁盘、解码和数据库写入抖动影响，不能推断跨机器吞吐量或整局推理速度。

复测使用独立临时消息服务和每次新建的空 MySQL 库，库名以 _test 结尾。沿用迁移文档的连接变量。RabbitFramesIT 需测试库 TRIGGER 权限模拟回滚。FrameThroughputIT 读取 REPLAY_BENCH_DIR、REPLAY_BENCH_IDS（三个逗号分隔的录像 UUID）、REPLAY_BENCH_WORKERS（1 或 2）。示例命令如下。

```powershell
mvn test -Dtest=RabbitFramesIT -DrabbitPort=5672
mvn test -Dtest=FrameThroughputIT -Drabbit=false
mvn test -Dtest=FrameThroughputIT -Drabbit=true -DrabbitPort=5672 -Dprefetch=1
```

压测会声明随机名称的持久队列，结束后随隔离测试环境一起回收。
