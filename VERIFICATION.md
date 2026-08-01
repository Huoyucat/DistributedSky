# 0.3.0 验收记录

验收日期：2026-07-31（JDK 25，纯无头 Dedicated Server）

| 命令/检查 | 结果 |
|---|---|
| `./gradlew test` | 249 个 JUnit 测试通过，0 失败 |
| `./gradlew build` | 通过 |
| `./gradlew :central:runGameTest` | 5 个服务端 GameTest 通过 |
| `./gradlew :worker:runGameTest` | 3 个服务端 GameTest 通过 |
| `./gradlew headlessIntegrationTest` 对应脚本 | 三 Shard、mTLS、1 Tick 帧、原版 TCP 玩家、切岛、fencing、Journal 重放通过 |
| 生产 Central JAR 内容检查 | 不含 `lanTest` 原版协议驱动器 |

最终闭环产物保留在 `build/dsky-v3-integration-xMRhTYFR/`。真实原版协议驱动器完成：

1. 登录 Central 并等待 Worker-A 所有权 ACK；
2. 发送创造槽、移动和放置输入；
3. 验证 Worker 世界变更经 Central 镜像成为原版方块更新包；
4. 执行 `/island visit shard-b`，在 ownership epoch 2 再次由 Worker-B 计算；
5. 断线前强制发布世界和玩家状态，并正常释放 Worker；
6. 杀死 Worker-B，验证 A/C 独立推进、B 租约过期和 fencing；
7. Worker-B 从可信状态恢复；
8. Central 重启后从原子 Journal 批次恢复三个 Shard，玩家基线哈希链可回放。

重启恢复结果：

```text
shard-a → durable revision 36, tick 35, 5 batches
shard-b → durable revision 46, tick 45, 1 batch
shard-c → durable revision 42, tick 41, 5 batches
```

生产产物 SHA-256：

```text
aebb5b8a029691795e338b9b00f4d1a16ff150450bc4c7b950436e4357595b3e  distributed-sky-central-0.3.0.jar
e6eb22548a9881e1350dcefcee421e2e2f73865bc84062b8698b6c7b4c461991  distributed-sky-worker-0.3.0.jar
```

测试专用协议驱动器位于 `central/src/lanTest`，由 `lanTestJar` 单独生成；它不进入
`distributed-sky-central-0.3.0.jar`。当前结果证明单真人创造放置、客户端镜像和切岛
主链可运行，不等于已完成三真人 30 分钟或全部容器/战斗的生产验收。
