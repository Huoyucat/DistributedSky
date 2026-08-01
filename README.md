# DistributedSky 0.3.0

DistributedSky 是 Minecraft 26.2 / Fabric 的纯服务端技术 Demo：原版客户端只连接
Central；三块基岩各代表一个空岛 Shard，并固定交给不同 Worker 以 1 Tick 帧计算。
Central 保留玩家网络连接，负责输入排序、结果验证、客户端镜像和权威持久化。

当前版本已经打通单个真人玩家登录、创造模式放置、镜像回包和 `/island visit` 切岛的
真实原版协议闭环。它仍是技术 Demo，不应直接承载不可恢复的生产世界；测试真实地图前
请在 Minecraft 进程外备份整个 Central 服务端目录。

## 架构

```text
原版 26.2 客户端（无需 Mod）
              │
              ▼
Central（登录/网络、PlayerInput、只读镜像、Journal、唯一权威）
  ├── shard-a ──mTLS── Worker-A（世界 + VirtualPlayer Tick）
  ├── shard-b ──mTLS── Worker-B（世界 + VirtualPlayer Tick）
  └── shard-c ──mTLS── Worker-C（世界 + VirtualPlayer Tick）

每条链：Snapshot → Lease → TickFrame(1) → Delta → Central 验证/镜像 → ACK
```

- 每个 Shard 拥有基岩所在的一个 16×16 区块；周围半径 2 的 5×5 halo 只读可见。
- 每岛最多一名玩家；Worker 固定绑定，不自动故障转移。
- 玩家实体、移动、创造背包和岛内交互由 Worker 的无网络 VirtualPlayer 计算。
- Central 中的玩家和区块只是非 Tick 镜像；原版输入被转换为有序、可去重的
  `PlayerInput`。
- 每 Shard 最多一个未 ACK 的 1 Tick 帧。租约 TTL 30 秒，心跳 5 秒，续约 10 秒。
- 租约过期会增加 fencing epoch；旧 Worker 的迟到帧永久拒绝，其他岛继续运行。
- halo 写入、玩家或实体越过 owned chunk、Worker 外部 ticket 均被拒绝。
- `/island visit <shardId>` 排空源帧、强制发布源 Journal，再切换 ownership epoch。

## 权威持久化

在线热路径不逐 Tick 保存 MCA。Central 先在内存验证和提交帧，然后每 10 Tick或累计
4 MiB 把世界 Delta、玩家 NBT 和帧哈希链发布为原子 Journal 批次：

```text
world/data/distributed-sky/
├─ central-state.json
└─ shards/<shardId>/
   ├─ snapshots/CURRENT
   ├─ snapshots/<generation>-<snapshotId>/
   └─ delta-journal/<snapshotId>/
      ├─ HEAD.json
      └─ batches/<batchId>/
```

玩家接管后的第一帧总会携带一次规范 NBT 基线，即使状态没变化；因此背包和玩家哈希链
可独立恢复。正常关服、退出、切岛和 Worker 断线会强制发布未满 10 Tick 的批次。
Central 异常崩溃最多回退到最后 durable HEAD（默认最多 9 Tick），不会相信 Worker
尚未持久化的超前状态。

每 12,000 Tick 或 Journal 达 64 MiB 会生成新 Snapshot，保留最近两份。MCA 是
Snapshot 的物化缓存，不是在线逐帧权威来源。

## 固定版本与模块

| 组件 | 版本 |
|---|---:|
| Minecraft | 26.2 |
| Fabric Loader | 0.19.3 |
| Fabric API | 0.154.2+26.2 |
| Fabric Loom | 1.17-SNAPSHOT（当前解析 1.17.17） |
| Java | JDK 25 |
| Gradle Wrapper | 9.5.1 |
| 映射 | 26.2 内置官方命名 |

- `common`：协议 v3、严格 JSON、哈希、租约、输入、玩家/世界 Delta。
- `minecraft-shared`：规范 NBT、玩家状态和客户端效果语义编码。
- `central`：登录门控、输入路由、只读镜像、Journal、Snapshot 和 mTLS 服务。
- `worker`：单 Shard 世界、VirtualPlayer、原版 Tick 和边界守卫。
- `run-central`、`run-worker`：Dedicated Server 开发沙箱。

没有客户端入口，不需要 Xvfb。`common` 和 `minecraft-shared` 已打入两个生产 JAR，
不要单独安装；Central 与 Worker 不要装进同一个服务端。

## 构建与国内源

```bash
java -version
./gradlew test
./gradlew build
```

生产 JAR：

```text
central/build/libs/distributed-sky-central-0.3.0.jar
worker/build/libs/distributed-sky-worker-0.3.0.jar
```

Wrapper 优先腾讯云并校验官方 SHA-256；普通依赖先尝试阿里云，Minecraft 清单、库和
资源优先 BMCLAPI，再回退 Fabric、Maven Central、Gradle Plugin Portal 和 Mojang。
仓库不保存代理或凭据，只继承运行环境。Loom 是唯一 SNAPSHOT 例外，并由 Gradle
dependency verification 固定解析构件。

## mTLS 与配置

示例见：

- `config-examples/distributed-sky-central.json`
- `config-examples/distributed-sky-worker-a.json`
- `config-examples/distributed-sky-worker-b.json`
- `config-examples/distributed-sky-worker-c.json`

Central 证书 SAN 必须匹配 `centralHost`；Worker 证书 SAN 必须匹配自己的
`workerId`。Central truststore 导入三张 Worker 证书，每台 Worker truststore 导入
Central 证书。密码只从配置指定的环境变量读取，例如：

```bash
export DSKY_CENTRAL_KEYSTORE_PASSWORD='...'
export DSKY_CENTRAL_TRUSTSTORE_PASSWORD='...'
export DSKY_WORKER_KEYSTORE_PASSWORD='...'
export DSKY_WORKER_TRUSTSTORE_PASSWORD='...'
```

完整 `keytool` 示例在 `scripts/headless-integration-test.sh`。配置使用严格 JSON；
未知字段、错误类型或放宽安全参数会使启动失败，损坏配置不会被默认值覆盖。

## 三空岛准备

1. 在 Overworld 放置三块基岩；基岩不要求位于区块中心。
2. 三个 owned chunk 的切比雪夫距离至少为 5，避免 5×5 halo 重叠。
3. 把世界出生点移出所有 halo，并移除其中的 `/forceload`。
4. 让玩家、载具和跨边界实体离开 halo，断开跨边界活塞、流体和红石。
5. 管理员准星指向 8 格内的基岩，依次执行：

```mcfunction
/dsky shard register shard-a worker-a
/dsky shard register shard-b worker-b
/dsky shard register shard-c worker-c
```

然后先启动 Central，再启动三台 Worker，并分别执行：

```mcfunction
/dsky shard start shard-a
/dsky shard start shard-b
/dsky shard start shard-c
```

## 玩家登录与命令

原版 Minecraft 26.2 客户端直接连接 Central。登录门控会异步等待 Worker ACK：

- 优先进入上次空岛，否则按 `shardId` 选择空闲岛。
- Worker 不健康、岛被占或无空岛时，客户端收到明确断开原因。
- 同 UUID 第二次登录被拒绝。

玩家切岛：

```mcfunction
/island visit shard-b
```

管理员命令：

```text
/dsky status [shardId]
/dsky shard start <shardId>
/dsky shard pause <shardId>
/dsky shard resume <shardId>
/dsky shard snapshot <shardId>
/dsky shard remove <shardId> confirm
```

## 测试

```bash
# JUnit
./gradlew test

# 纯 Dedicated Server GameTest
./gradlew :central:runGameTest
./gradlew :worker:runGameTest

# Central + 三 Worker + 原版 26.2 TCP 协议驱动器
./gradlew headlessIntegrationTest
```

无头闭环会创建三个同 MCA 的 Shard，经 mTLS 连续推进，并用测试专用的原版协议驱动器
验证：

- 无客户端 Mod 的登录与配置/游戏协议切换；
- Worker-A 创造放置 → Central 镜像 → 原版方块更新包；
- `/island visit shard-b` 后由 Worker-B 再次计算；
- 退出前玩家/世界强制持久化；
- 杀死 Worker-B 后 A/C 继续、B 过期 fencing、同一 Worker 恢复；
- Central 重启从 durable Journal 回放 chunk/entity/POI 和玩家基线。

协议驱动器位于 `central/src/lanTest`，只打入测试 JAR，绝不会进入生产 Central JAR。
脚本需要 Bash、JDK `keytool` 与 `jq`，产物保留在
`build/dsky-v3-integration-*/`。

## 当前限制

已打通的真人路径是创造模式移动/飞行、创造槽、放置、客户端方块镜像和切岛核心闭环。
协议与实现还包含挖掘、使用物品、攻击、实体、箱子/熔炉菜单及效果翻译，但尚未完成
“三名真人同时在线 30 分钟”的完整验收，因此当前仍不是生产就绪版本。

另外：

- 目前切岛是顺序执行的 durable release/acquire；持久化 transfer intent 和逐阶段
  Central 崩溃恢复还需加强。
- 玩家全局档案和各岛最后安全位置尚未形成独立、完整的长期索引。
- POI 已参与 Worker Delta/哈希，Central 在线镜像仍主要服务客户端可见状态。
- 实体组件变化时采用重建镜像，尚未优化为细粒度实体补丁。
- 尚未验收同岛多人、生存模式、跨边界实体迁移、自动 Worker 故障转移或不可信
  Worker 重放抽查。

下一阶段优先完成三真人并发、容器/攻击的真实 TCP 验收、持久化切岛意图、全局玩家档案
和 10,000 帧延迟/背压指标，再考虑让玩家本机 Worker 做弱同步预测。
