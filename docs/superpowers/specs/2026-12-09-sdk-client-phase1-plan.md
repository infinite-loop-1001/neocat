# NeoCat SDK 一期演进规划与设计方案

## Steps

- [x] 迭代 1（T1.1 ～ T1.5）：传输引擎加固、自观测、双端 Token/Gzip 闭合、Web 路由模板与死代码清理
- [x] 迭代 2（T2.1 ～ T2.3）：节点 API 表达力补全、Trace 传播出口与 JVM Heartbeat 自动化
- [x] 迭代 3（T3.1 ～ T3.8）：七大生态自动插桩（Spring HTTP、OpenFeign、MySQL、Redis、Kafka、RocketMQ、Logback/Log4j2）
- [ ] 迭代 4（T4.1 ～ T4.3）：SDK 依赖治理（去 Guava + Shade Protobuf）、打包发布规范与 `neocat-backend` 自监控联调

## 1. 背景与一期边界

当前 `client-java` 与 `client-java-spring` 已完成静态 API、环境懒初始化、CAT 风格本地嵌套 MessageTree 与离线单测闭环（`client-java` 103 条、`client-java-spring` 33 条通过）。本方案面向生产接入，聚焦**传输健壮性、协议安全闭合、采集表达力、七大生态自动插桩与零冲突分发**。

**明确不在本期范围内**：
- **跨线程上下文传播**（线程池 / `CompletableFuture` / `ForkedTransaction`）：一期不做，待一期上线稳定后单拉专项。
- **MQ 依赖拓扑边**：Kafka / RocketMQ 发送端只记 `TRANSACTION`，不额外发 `REMOTE_CALL` 进依赖图；依赖图本期聚焦服务间 RPC/HTTP（OpenFeign）。
- **旧版 JDK 8/11 兼容**：维持 JDK 17 + Spring Boot 3 基线（如后续需覆盖老业务再单列）。

---

## 2. 迭代 1：传输健壮性与契约闭合

### 2.1 批量刷新引擎改造（`NeoCatClient`）
- **双触发机制**：队列达到 `batchSize` 时主动唤醒刷新线程；若队列仍有积压则连续 drain 发送，不足一批再按 `flushIntervalMillis` 定时等待，解除当前 `batchSize / flushInterval` 的硬吞吐上限。
- **双维度切分（树数 + 字节数）**：`flushOnce` 与停机 `flushRemaining` 统一按以下上限切分批次，避免触发后端 `400 BATCH_TOO_LARGE`（默认 200 棵 / 1 MiB）：
  - 单批树数 ≤ `min(config.batchSize, 200)`；
  - 单批序列化字节 ≤ `maxBatchBytes`（默认 768 KiB，预留服务端 1 MiB 缓冲；单棵超限树单独判定并丢弃计数，不阻塞后续正常树）。
- **零业务开销自观测**：
  - 使用 `LongAdder` 维护只读指标快照 `NeoCat.stats()`：`offeredTrees`、`droppedQueueFull`、`droppedTreeOverflow`、`abandonedTrees`、`sentBatches`、`sentTrees`、`sendFailures`、`rejectedBatches`、`serverDroppedTrees`、`queueSize`、`lastErrorSummary`、`lastSuccessEpochMs`。
  - 后台刷新线程采用**时间窗限流日志**（默认 60s 最多输出 1 条脱敏 `WARN` 摘要，恢复时输出 1 条 `INFO`），不泄露 `X-NC-Token` 与业务报文；非 2xx 或服务端异常响应时解析 `IngestResponse` 记录错误码。

### 2.2 双端 Token 鉴权与 Gzip 压缩闭合
- **Token 鉴权**：
  - 后端 `IngestController`（或前置校验）在 `IngestConfig.AUTH_TOKEN` 非空时校验请求头 `X-NC-Token`（常量时间比对），缺失或不匹配返回 `401` + `IngestResponse(REJECTED)`，防止测试/误配流量污染自动发现目录与触发误告警。
- **Gzip 压缩**：
  - `HttpMessageSender`：当序列化字节 > `64 KiB`（可配置阈值）时自动 gzip 压缩并附加 `Content-Encoding: gzip`。
  - 后端 `POST /api/v1/ingest`：检测 `Content-Encoding: gzip` 后**流式限长解压**（解压上限 `<= IngestConfig.MAX_BATCH_BYTES`，防 Gzip Bomb），超限直接返回 `400 BATCH_TOO_LARGE`。

### 2.3 Spring Web 路由模板与 API 清理
- `NeoCatWebInterceptor.nameOf(request)` 优先取 `HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE`（如 `GET /api/orgs/{id}`），未命中时再回退归一化 URI，消除路径参数高基数风险。
- 删除全仓零引用的残留公开类型 `com.neocat.client.RemoteCall` 与 `com.neocat.client.Record`。
- 同步更新 `docs/neocat-technical-design/04-ingest-protocol.md` §8.2 配置表（补齐 `neocat.max.nodes.per.tree`、`message_id` 实际格式及压缩/鉴权说明）。

---

## 3. 迭代 2：节点 API 表达力、Trace 传播与 JVM Heartbeat

### 3.1 节点 API 表达力补全
- **自定义 Tags**：为 `Transaction`、`RemoteCallHandle` 与 `NeoCat.logEvent(...)` 增加 tag 写入能力（`addTag(String key, String value)` / `logEvent(category, name, status, tags)`），内置键数量与单值长度保护，避免大文本撑爆单树。
- **RemoteCall 补全**：`RemoteCallHandle` 增加 `setStatus(Throwable)`、`setException(Throwable)` 与 `setDownstreamAddress(String)`，对齐 `ingest.proto` 字段定义。
- **异常事件与堆栈完善**：新增 `NeoCat.logError(String category, String name, Throwable error)` 与带 `tags` 重载（无 `Throwable` 时也支持以失败 `EVENT` 记录错误摘要）；`LocalMessageTree` 序列化 `ExceptionInfo` 时包含 `cause` 链并限制最大深度与字符数。
- **易用性增强与显式耗时**：`Transaction` 与 `RemoteCallHandle` 实现 `AutoCloseable`（`close()` 委托 `complete()`），兼容原有 `try/finally` 写法；`Transaction` 提供 CAT 风格的 `setDurationInMillis(long durationMs)`（不调用时按 `System.nanoTime()` 自动计时，调用后以显式耗时落盘且负值钳位到 0，供 MQ 端到端消费延迟等场景复用，不额外暴露顶层静态 API）。

### 3.2 跨服务 Trace 传播出口
解决当前“只有 `attachTrace` 入口、无公开读取/注入出口”的问题：
- 统一透传 Header 约定：`X-NC-Root-Id`、`X-NC-Parent-Id`（MQ 附加 `X-NC-Send-Time`）。
- `NeoCat` 暴露框架无关的传播方法：
  - `NeoCat.injectTrace(BiConsumer<String, String> setter)`：将当前活动树的 `rootMessageId` 与 `messageId` 写入外部载体；
  - `NeoCat.extractTrace(Function<String, String> getter)`：从外部载体提取上游 ID 并绑定到当前线程；
  - `NeoCat.currentTraceId()`：返回当前线程活动树的 `rootMessageId`（用于业务日志 MDC 关联，无活动树返回空串）。
- 时序约束：出站须先创建 `RemoteCallHandle` / `Transaction` 再 `injectTrace`；入站须先 `extractTrace` 再创建根 `Transaction`。

### 3.3 JVM Heartbeat 自动化与现代 GC 适配
- 扩展 `JvmHeartbeatSampler` 识别 JDK 17+ 常见 ZGC（含分代 ZGC）与 Shenandoah 内存池/收集器名称。
- 在 `client-java-spring` 增加可选定时采集配置 `NeoCatHeartbeatConfiguration`（默认开启或按 `neocat.heartbeat.enabled=true` 控制，默认间隔 60s，独立单守护线程，应用退出时优雅关闭）。

---

## 4. 迭代 3：七大生态自动插桩

在 `client-java-spring` 中按中间件拆分为独立 `@AutoConfiguration` 类，统一遵循：
- **依赖全部 `<scope>provided</scope>`**，通过 `@ConditionalOnClass` 按业务类路径自动生效；
- **逐组件独立开关**：`neocat.instrumentation.<name>.enabled`（默认 `true`）；
- **安全红线**：监控异常全吞不改变业务结果、绝不采集敏感凭据/SQL 参数/缓存 Value/MQ Body、严格防高基数。

| 组件 | 扩展点 | 节点建模 | 关键规范 |
|---|---|---|---|
| **Spring HTTP** | `NeoCatWebInterceptor` | `TRANSACTION("URL", "<METHOD> <routeTemplate>")` | `preHandle` 先 `extractTrace` 再建根事务；保留路径/Header 双层白名单；异步 `detachTrace`、完成 `clearTrace`；可选同步写入 SLF4J MDC（`neocat.traceId`） |
| **OpenFeign** | 包装 `feign.Client` + `RequestInterceptor` | `REMOTE_CALL(downstream=Target.name, callType="HTTP", name="<METHOD> <template>")` | 先建 `RemoteCallHandle` 再 `injectTrace`；记录 `downstreamAddress`、HTTP 状态码 tag 与异常栈 |
| **MySQL / SQL** | JDBC 层代理（`DataSource` `BeanPostProcessor` 包装 `Connection`/`Statement`/`PreparedStatement`，通吃 MyBatis/MyBatis-Plus/JPA/JdbcTemplate） | 遵循 CAT 模型：`TRANSACTION("SQL", "<归一化SQL模板>")` + 子 `EVENT("SQL.Method", "<动词>")` + 子 `EVENT("SQL.Database", "<脱敏库地址>")` | SQL 归一化：字面量→`?`、`IN (?,?,...)`→`IN (?)`、压空白、限长截断；不含 SQL 参数与库密码；自动命中后端 `SLOW_SQL` |
| **Redis** | Spring Data Redis `RedisConnectionFactory` 代理（或 Lettuce 监听） | `TRANSACTION("CACHE", "Redis.<CMD>")` | 严禁把完整 Key 放进 Name；可选 tag 记录库号与脱敏前缀；不采 Value；自动命中后端 `SLOW_CACHE` |
| **Kafka** | `ProducerInterceptor` / `ConsumerFactory`（`RecordInterceptor`） | 均走 `TRANSACTION`：<br>• `Kafka.Producer`，Name=`<topic>`<br>• `Kafka.Consumer`，Name=`<topic>:<group>`<br>• `Kafka.Latency`，Name=`<topic>:<group>`（`setDurationInMillis`） | 生产端通过 Kafka `Headers` 注入 `X-NC-Root-Id`、`X-NC-Parent-Id`、`X-NC-Send-Time`；消费端先 `extractTrace` 再开根事务并记录 `Kafka.Latency`（`max(0, now - sendTime)`），拿不到 `group` 时兜底回退为 `<topic>`，同时写入 `topic`/`group` tags；`finally` 必调 `clearTrace()`；不发 `REMOTE_CALL` |
| **RocketMQ** | 原生 `SendMessageHook` + `ConsumeMessageHook` | 均走 `TRANSACTION`：<br>• `RocketMQ.Producer`，Name=`<topic>`<br>• `RocketMQ.Consumer`，Name=`<topic>:<group>`<br>• `RocketMQ.Latency`，Name=`<topic>:<group>` | 通过 `Message.putUserProperty` / `getUserProperty` 透传 Trace 与 `X-NC-Send-Time`；拿不到 `group` 时兜底回退为 `<topic>`，同时写入 `topic`/`group` tags；消费完成 `finally` 必调 `clearTrace()`；不发 `REMOTE_CALL` |
| **日志错误采集（Logback / Log4j2）** | `AppenderBase<ILoggingEvent>`（Logback）与 `AbstractAppender`（Log4j2），启动时自动挂载至 `ROOT` Logger（支持配置关闭与排除 logger） | • 带 `Throwable`：`EVENT("Error", "<异常类名>", "ERROR")` + `ExceptionInfo` + `tags(logger, message)`<br>• 纯 `log.error(msg)`：`EVENT("Error", "<loggerName>", "ERROR")` + `tags(message)` | 默认仅采集 `ERROR` 级别，自动命中后端 Problem `EXCEPTION` 聚合；**严禁用动态日志原文当 Name**（防高基数，日志原文截断放 `tags`）；内置 `com.neocat.*` logger 排除 + `ThreadLocal` 重入守卫，严防日志递归死循环 |

---

## 5. 迭代 4：SDK 依赖治理、打包发布与自监控验收

### 5.1 依赖治理（彻底消除业务方冲突）
- **移除 SDK 的 Guava 依赖**：`client-java` 与 `client-java-spring` 当前仅 5 处使用 `Lists`/`Maps`/`MapMaker`，改用标准 JDK 集合与轻量 `WeakReference`/`ReferenceQueue` 注册表（作为对外 SDK 基础库的编码规范显式例外，附测试守护）。
- **Shade + Relocate `protobuf-java`**：
  - 将 `JvmHeartbeatSampler.payload(Map)` 从 `public` 收窄为包私有，使 `client-java` 公开 API 面零 Protobuf 类型暴露；
  - 使用 `maven-shade-plugin` 将 `com.google.protobuf` 与内部协议包 `com.neocat.protocol.ingest.v1` 重定位至 `com.neocat.client.shaded.*`（同时兼容业务方版本共存与 `neocat-backend` Spring Modulith 边界），配合 `<minimizeJar>true</minimizeJar>` 与 `dependency-reduced-pom.xml`，实现对外 **零三方运行时传递依赖**；
  - 保留 `target/generated-sources/protobuf/java` 源码比对，不破坏 `scripts/check-protocol-drift.mjs`。

### 5.2 发布与验收基线
- **工程化规范**：保持 `client-java` 与 `client-java-spring` 独立 POM 分别以 `-f` 构建（不设根聚合 POM）；发布采用 SemVer（禁止生产用 `SNAPSHOT`），随包发布 `-sources.jar`。
- **发布前守门**：新增“外部旧版本 Guava/Protobuf 共存冒烟测试”与“高并发入队/满队列降级基准测试”。
- **自监控验收**：在 `neocat-backend` 接入本 SDK（配置 `/api/v1/ingest` 防递归排除白名单），按 `docs/development/integration-test-runbook.md` 与 `docs/business-test-cases/09-self-observation.md` 完成真实端口联调，再进入业务服务灰度推广。

---

## 6. 任务拆解清单（WBS，共 19 项）

### 迭代 1：传输加固、双端安全闭合与基础清理
- [x] **T1.1** 刷新引擎双触发 + 双维度切分（`client-java`）
- [x] **T1.2** 无锁自观测指标 `NeoCat.stats()` + 限流日志 + `IngestResponse` 解析（`client-java`）
- [x] **T1.3** 双端 Gzip 压缩 + 服务端流式限长解压防 Gzip Bomb（`client-java` + `backend`）
- [x] **T1.4** 后端 `X-NC-Token` 常量时间鉴权闭合（`backend`）
- [x] **T1.5** Spring Web 路由模板归一化 + 清理 `RemoteCall`/`Record` + 更新协议文档（`client-java` + `client-java-spring` + `docs`）

### 迭代 2：节点 API 表达力、Trace 传播出口与 JVM Heartbeat
- [x] **T2.1** 节点 API 表达力补全（`tags`、`RemoteCallHandle` 异常与下游地址、`NeoCat.logError`、`cause` 链截断、`AutoCloseable`、`Transaction.setDurationInMillis`）
- [x] **T2.2** 框架无关 Trace 传播出口（`injectTrace` / `extractTrace` / `currentTraceId`）
- [x] **T2.3** JVM Heartbeat 现代 GC（ZGC/Shenandoah）适配 + `client-java-spring` 定时采集配置

### 迭代 3：七大生态自动插桩（`client-java-spring`）
- [x] **T3.1** 插桩基础设施与公共开关配置（`NeoCatInstrumentationProperties` + 安全脱敏/截断工具）
- [x] **T3.2** Spring HTTP 增强（统一 `extractTrace` + 可选 SLF4J MDC `neocat.traceId`）
- [x] **T3.3** OpenFeign 自动插桩（`REMOTE_CALL` + `injectTrace`）
- [x] **T3.4** MySQL / SQL 自动插桩（CAT JDBC 代理 + SQL 归一化 + `SQL.Method` / `SQL.Database`）
- [x] **T3.5** Redis 自动插桩（`TRANSACTION("CACHE", "Redis.<CMD>")`）
- [x] **T3.6** Kafka 自动插桩（`Kafka.Producer`=`<topic>`，`Kafka.Consumer`/`Kafka.Latency`=`<topic>:<group>`）
- [x] **T3.7** RocketMQ 自动插桩（`RocketMQ.Producer`=`<topic>`，`RocketMQ.Consumer`/`RocketMQ.Latency`=`<topic>:<group>`）
- [x] **T3.8** 日志错误采集（Logback + Log4j2 自动挂载 + 双重防递归守卫）

### 迭代 4：依赖治理、打包发布规范与自监控联调
- [x] **T4.1** 移除 SDK 的 Guava 依赖与边界守护单测
- [x] **T4.2** 收窄 `JvmHeartbeatSampler.payload` + Shade/Relocate `protobuf-java` + `-sources.jar` + 共存冒烟与基准测试
- [x] **T4.3** `neocat-backend` 自监控接入（排除 `/api/v1/ingest`）与现场联调准备
