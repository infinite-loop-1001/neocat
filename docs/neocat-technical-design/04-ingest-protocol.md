# 04｜上报协议（HTTP + Protobuf）

## 1. 传输层

| 项 | 约定 |
|---|---|
| 方法/路径 | `POST /api/v1/ingest` |
| Content-Type | `application/x-protobuf` |
| Content-Encoding | 支持 `gzip`（SDK 超过 `neocat.gzip.threshold.bytes` 默认 64 KiB 且压缩收益为正时自动启用；服务端流式限长解压，上限为 `neocat.ingest.max-batch-bytes`，防 Gzip Bomb） |
| 协议版本 | 请求体内 `protocol_version`；当前唯一取值 `"1.0"` |
| 鉴权 | `neocat.ingest.auth-token` 非空时服务端按常量时间校验 `X-NC-Token`，缺失或无效返回 `401` + `IngestResponse(REJECTED, "20001")`；未配置时内网放行 |
| 响应 | Protobuf `IngestResponse`；同时镜像 `X-NC-Status` 头便于网关观测 |
| 幂等 | 由 `message_id` 承担，与 HTTP 层无关 |
| 重试 | 客户端允许重试；服务端幂等保证不重复统计 |

**为什么 Protobuf 而不是 JSON**：日十亿级调用下，批次体积与解析开销是第一成本；`client-java` 可复用同一 `.proto` 生成类，避免两套序列化语义。

### 1.1 协议事实源的位置（决策：方案 B）

**协议事实源是仓库根的单一份 `proto/neocat/ingest/v1/ingest.proto`，不设独立 Maven 协议模块。**

| 项 | 决定 |
|---|---|
| `.proto` 位置 | `proto/`（仓库根，非 Maven 模块，无 `pom.xml`、无工件） |
| `backend` | `protobuf-maven-plugin` 的 `protoSourceRoot` 指向 `${project.basedir}/../proto`，本模块内生成 |
| `client-java` | 同上，指向同一份 `.proto`，本模块内生成 |
| `client-java-spring` | 不生成协议类，直接依赖 `neocat-client-java` 的生成物 |
| 协议类的 Java 包 | 两端均为 `com.neocat.protocol.ingest.v1`（同一 `java_package`） |
| 服务端框架注解 | 仅存在于 `backend` 的 `com/neocat/protocol/ingest/v1/package-info.java` |

**为什么不设协议模块**：参照 `dianping/cat` —— CAT 的客户端 `lib/java` 自带一套消息模型，**不依赖** `cat-core`，客户端是零框架依赖的独立工件。若把协议抽成独立模块并让 SDK 依赖它，协议产物就会连带服务端关注点（本项目中曾出现 `spring-modulith-api` 混入协议 artifact）。

同理，Spring 接入代码**不放进 `client-java`**，而是独立的可选模块 `client-java-spring`（§8.3）：核心 SDK 的类路径上依旧不存在 `org/springframework`，`NeoCatSdkSpec` 里那条「SDK 类路径无 Spring」的断言继续成立。Spring 与 Servlet 依赖在该模块中为 `provided`，不会向业务传递框架版本。

**为什么不「两端各存一份」**：CAT 的契约是文本/二进制线格式，漂移只能人工比对；而 Protobuf 的字段号一旦两侧不一致，**不报错、静默解析错位**，数据整体错乱。因此保留**单一 `.proto` 源文件**，两端各自从它生成。

**依赖隔离与自监控兼容**：`client-java` 打包阶段通过 `maven-shade-plugin`（`<minimizeJar>true</minimizeJar>` + `dependency-reduced-pom.xml`）将 `com.google.protobuf.*` 与内部协议类 `com.neocat.protocol.ingest.v1.*` 重定位至 `com.neocat.client.shaded.*`，同时移除 Guava 依赖，实现对外**零三方运行时传递依赖**；`neocat-backend` 引入 `neocat-client-java-spring` 做自监控时与后端原生协议类及 Spring Modulith 模块边界零冲突。源码目录 `target/generated-sources/protobuf/java` 保持未重定位生成物，不影响 §2.1 漂移比对。

**如何防止漂移**：两端生成物可逐字节比对——见 §2.1。

## 2. Protobuf Schema

Heartbeat 2026-10-02 扩展保留原字段号 1–5 并增加 scalar presence，新增 6–20 分项；
`presence_aware=true` 时所有字段仅按 presence 入桶，负数/未定义不上报。
旧客户端没有标记时，原 5 项省略的 scalar 继续按旧默认零解释，新增分项依旧缺失。
同一毫秒冲突采样用较大值稳定打破平局，跨毫秒始终按事件时间选择最后值。

```proto
syntax = "proto3";
package neocat.ingest.v1;
option java_package = "com.neocat.protocol.ingest.v1";
option java_multiple_files = true;

// ── 请求 ────────────────────────────────────────────────
message IngestRequest {
  string protocol_version = 1;        // "1.0"
  repeated MessageTree trees = 2;     // 单批次上限见 §4
}

message MessageTree {
  string service_name       = 1;      // 服务唯一标识；同名即同一服务
  string instance_id        = 2;      // 通常为 IP，不强制格式
  string message_id         = 3;      // 全局唯一；树级幂等键（SDK 默认 <trace_id>-<root_node_id>）
  string root_message_id    = 4;      // 可选：NeoCat 入口树 message_id（入口树等于自身，跨服务透传；外部网关入口为空）
  string parent_message_id  = 5;      // 可选：跨服务调用时的直接来源（上游）MessageTree message_id（入口树或上游非 NeoCat 时为空）
  int64  tree_timestamp     = 6;      // 树内最早节点事件时间，epoch millis
  repeated Node nodes       = 7;
  string trace_id           = 8;      // 跨服务全链路标识（W3C 32 位小写 hex）
  string caller_node_id     = 9;      // 触发本次调用的上游 Transaction node_id（W3C 16 位小写 hex；入口树为空）
}

message Node {
  string node_id            = 1;      // 树内唯一（SDK 生成 W3C 16 位小写 hex）
  Kind   kind               = 2;
  string category           = 3;      // 见 §3.2
  string name               = 4;
  string status             = 5;      // "0" 成功；其他值（含 "ERROR"）非成功
  int64  timestamp          = 6;      // 事件时间，epoch millis（报表时间桶依据）
  int64  duration_ms        = 7;      // 仅 TRANSACTION 有意义
  string parent_node_id     = 8;      // 树内父节点；可空

  MetricValue metric         = 9;     // kind = METRIC
  Heartbeat   heartbeat      = 10;    // kind = HEARTBEAT（JVM）
  RemoteCall  remote_call    = 11;    // kind = TRANSACTION 且为远程调用时填写
  ExceptionInfo exception    = 12;    // kind = TRANSACTION / EVENT 非成功时填写

  map<string, string> tags   = 13;    // 任意附加标签
}

enum Kind {
  reserved 5;
  reserved "REMOTE_CALL";

  KIND_UNSPECIFIED = 0;
  TRANSACTION      = 1;
  EVENT            = 2;
  HEARTBEAT        = 3;
  METRIC           = 4;
}

message MetricValue {
  string name                = 1;     // 指标名
  double value               = 2;
  map<string, string> labels = 3;     // 标签键由上报方自定，平台不预注册
}

message Heartbeat {
  optional int64 heap_used_bytes = 1;
  optional int64 heap_max_bytes = 2;
  optional int64 gc_count = 3;
  optional int64 gc_time_ms = 4;
  optional int64 thread_count = 5;
  optional int64 young_used_bytes = 6;
  optional int64 young_committed_bytes = 7;
  optional int64 young_max_bytes = 8;
  optional int64 old_used_bytes = 9;
  optional int64 old_committed_bytes = 10;
  optional int64 old_max_bytes = 11;
  optional int64 metaspace_used_bytes = 12;
  optional int64 metaspace_committed_bytes = 13;
  optional int64 metaspace_max_bytes = 14;
  optional int64 young_gc_count = 15;
  optional int64 young_gc_time_ms = 16;
  optional int64 old_gc_count = 17;
  optional int64 old_gc_time_ms = 18;
  optional int64 full_gc_count = 19;
  optional int64 full_gc_time_ms = 20;
  bool presence_aware = 21;
}

message RemoteCall {
  string downstream_service = 1;      // 被调用服务名
  string downstream_address = 2;      // 可空
  string call_type          = 3;      // RPC / HTTP / MQ / ...
  string status             = 4;      // "0" 成功
}

message ExceptionInfo {
  string exception_name     = 1;      // Problem 异常聚合键
  string exception_message   = 2;     // 仅保留在取样与原始树
  string stack_trace          = 3;
}

// ── 响应 ────────────────────────────────────────────────
message IngestResponse {
  Status status              = 1;
  string code                = 2;     // 具体原因，见 §5
  int32  accepted_trees      = 3;
  int32  duplicate_trees     = 4;
  int32  dropped_trees       = 5;
  int32  rejected_trees      = 6;
  string message             = 7;
}

enum Status {
  ACCEPTED  = 0;   // 已接受处理尝试（不代表报表已完成）
  DUPLICATE = 1;   // 幂等命中
  DROPPED   = 2;   // 队列满，业务不阻塞
  REJECTED  = 3;   // 校验失败或过期
}
```

### 2.1 协议漂移的机械性证据（方案 B 的必要配套）

方案 B 让两端各自生成，安全性完全依赖「两端确实生成自同一份 `.proto`」。这一条**必须可执行**，不能只靠约定：

```bash
mvn -o -q -f backend/pom.xml -DskipTests package
mvn -o -q -f client-java/pom.xml -DskipTests package   # 两端各自生成
diff \
  backend/target/generated-sources/protobuf/java/com/neocat/protocol/ingest/v1/IngestRequest.java \
  client-java/target/generated-sources/protobuf/java/com/neocat/protocol/ingest/v1/IngestRequest.java \
  && echo "OK：两端协议类逐字节一致"
```

**判定**：`diff` 无输出即两端同源；一旦有人只改其中一侧的生成配置（或另存一份 `.proto`），此处立即报错。

## 3. 语义映射

### 3.1 树级

| 字段 | 平台用途 |
|---|---|
| `service_name` | 服务目录、报表主键前缀 |
| `instance_id` | 实例目录、机器维度 |
| `trace_id` | W3C 32-hex 跨服务 Trace 聚合主键 |
| `message_id` | 单棵树全局唯一标识、幂等键、抽检下钻定位 |
| `root_message_id` | 可选：NeoCat 入口树 `message_id`（沿链路透传） |
| `parent_message_id` | 可选：直接来源（上游）`MessageTree` ID（通过 W3C `tracestate` `neocat=p:...` 透传） |
| `caller_node_id` | 触发本次调用的上游 `TRANSACTION` 节点 `node_id`（W3C `traceparent` 第 3 段） |
| `tree_timestamp` | 迟到判定与 Trace 过期计算 |

### 3.2 节点 → 分析域映射

| `kind` | `category` 取值 | 进入的分析域 | 说明 |
|---|---|---|---|
| `TRANSACTION` | `URL` / `SQL` / `CALL` / `CACHE` | Transaction、Problem | `duration_ms` 参与分位；超慢阈值派生慢类 Problem |
| `EVENT` | 自定义（如 `business`） | Event | **无耗时**，不产出分位 |
| `HEARTBEAT` | `jvm` | Heartbeat | 按实例存，不合并 |
| `METRIC` | 自定义 | Metric | 标签规范化后排名 |
| `REMOTE_CALL` | RPC/HTTP/MQ… | Dependency、Trace | 无论下游是否上报都产生依赖边 |
| 任意 kind 且 `status != "0"` | — | Problem | 派生 `EXCEPTION`，聚合键 = `exception_name` |

**Problem 派生规则（链路 19）**

```text
onNode(node):
  if node.status != "0":
       emit Problem(EXCEPTION, key = exception_name)
       // 完整 exception_message 只进取样与原始树，不作聚合键
  if node.kind == TRANSACTION and node.category in {URL, SQL, CALL, CACHE}:
       threshold = platform.slowThresholds[category]
       if node.duration_ms > threshold:
            emit Problem(SLOW_<category>, key = node.name)
  // 同一次调用可同时属于 EXCEPTION 与 SLOW_*
```

### 3.3 时间桶归属

报表时间桶使用**节点事件发生时间**（`Node.timestamp`），不使用服务端接收时间，也不把整棵树统一用 `tree_timestamp`：

- Transaction/Event/Problem 桶 = 对应节点的 `timestamp`；
- Heartbeat/Metric 桶 = 该节点的 `timestamp`；
- `tree_timestamp` 只用于迟到判定与 Trace 过期计算。

## 4. 校验规则

| 校验 | 规则 | 越界结果 |
|---|---|---|
| 协议版本 | 必须为已知版本 | `REJECTED / UNSUPPORTED_VERSION`（400） |
| 批次树数 | ≤ `neocat.ingest.max-trees-per-batch`（默认 200） | 400 `BATCH_TOO_LARGE` |
| 批次字节 | ≤ `neocat.ingest.max-batch-bytes`（默认 1 MiB） | 400 `BATCH_TOO_LARGE`（60004） |
| 单树节点数 | ≤ `neocat.ingest.max-nodes-per-tree`（默认 3000） | 400 `TREE_TOO_LARGE` |
| 必填字段 | `service_name`、`instance_id`、`message_id` 非空；长度 ≤ 256 | 400 `MALFORMED_TREE` |
| `node_id` 唯一性 | 树内唯一 | 400 `MALFORMED_TREE` |
| 事件时间 | ∈ `[当前自然小时起点 − 2h, now + 1min]` | 422 `TREE_EXPIRED`（整棵拒绝） |
| 数值合法性 | `duration_ms ≥ 0`、`metric.value` 有限 | 400 `MALFORMED_TREE` |

**迟到边界（链路 12）**：可接收「当前平台时区自然小时」与「刚结束的上一自然小时」。更早整棵拒绝，**不进入任何报表/依赖/Trace**，只写数据质量事件，且不触发历史回补。

**整棵原子性**：任一节点校验失败 → 整棵树拒绝；同一棵树不会只进入部分分析域。

## 5. 响应码

Protobuf v1 的 `code` 字段仍为 `string`：异常编号写为十进制数字字符串；正常/重复/丢弃等非异常结果仍使用文字标识。名称与编号的权威定义在后端 `ErrorCode` 枚举中。

| HTTP | `status` | `code` | 客户端行为 |
|---|---|---|---|
| 202 | `ACCEPTED` | `OK` | 正常 |
| 202 | `DUPLICATE` | `DUPLICATE` | 视为成功，不重试 |
| 202 | `DROPPED` | `QUEUE_FULL` | 视为成功，**不重试**（不补算） |
| 400 | `REJECTED` | `60001`（UNSUPPORTED_VERSION）/ `60002`（MALFORMED_TREE）/ `60004`（BATCH_TOO_LARGE）/ `60003`（TREE_TOO_LARGE） | 修正后重试 |
| 401 | `REJECTED` | `20001`（UNAUTHENTICATED） | 检查 `X-NC-Token` 配置，**不重试** |
| 409 | `REJECTED` | `60006`（ID_CONFLICT） | **不重试**，说明同 ID 内容漂移 |
| 422 | `REJECTED` | `60005`（TREE_EXPIRED） | **不重试**，说明时钟或积压异常 |
| 503 | `REJECTED` | `PLATFORM_INITIALIZING` | 退避重试 |

**语义边界**：`ACCEPTED` 只表示平台接受了处理尝试，**不表示报表已完成**。报表按分钟刷新（链路 11）。

## 6. 幂等（链路 14）

```text
fingerprint = sha256( 规范化序列化(MessageTree) )
// 规范化：字段按 tag 号排序；map 按键字典序；节点按 node_id 字典序；排除 float 精度噪声

决策表：
  未见过 message_id                    → 接收并处理
  已见过 且 fingerprint 相同            → DUPLICATE；不重复目录、统计、Trace、取样
  已见过 且 fingerprint 不同            → 409 ID_CONFLICT；写质量事件
```

查询路径：Caffeine 窗口（TTL 默认 120 分钟）优先；窗口外以 ClickHouse `nc_raw_tree` 存在性 + `fingerprint` 列兜底（7 天内精确）。

## 7. 过载（链路 15）

```text
offer(tree):
  成功 → ACCEPTED
  失败 → 计数 dropped++；写质量事件 QUEUE_FULL；返回 202 DROPPED
```

- 接收线程**永不阻塞**、**永不等**消费者；分析全部异步。
- 丢弃**不补算**、不回补历史。
- 记录：`nc_ingest_stat(分钟, accepted, duplicate, dropped, rejected, queue_watermark)`。
- 单分析域异常：写 `DOMAIN_FAILURE`，该域产生缺口，其他域不受影响（链路 16）。

## 8. 调用示例

### 8.1 HTTP（curl）

```bash
# 手工构造 1 棵树（二进制 proto 由 SDK 生成）
curl -sS -X POST http://localhost:8080/api/v1/ingest \
  -H 'Content-Type: application/x-protobuf' \
  -H 'X-NC-Token: dev-token' \
  --data-binary @tree.bin --output resp.bin -w '%{http_code}\n'
```

### 8.2 client-java（SDK）

所有记录入口均为静态方法，一个 JVM（同一 SDK 类加载器）只维护一个客户端。
SDK 首次调用记录或观测 API 时主动读取配置，无需创建/注入 `NeoCat` 对象。
推荐部署配置如下；JVM `-D` 参数优先于对应环境变量，空白值回退下一来源：

| JVM 参数 | 环境变量 | 默认值 |
|---|---|---|
| `neocat.endpoint` | `NEOCAT_ENDPOINT` | 必填；缺失时 no-op |
| `neocat.service.name` | `NEOCAT_SERVICE_NAME` | 必填；缺失时 no-op |
| `neocat.instance.id` | `NEOCAT_INSTANCE_ID` | 本机 IP；无法解析时 `unknown` |
| `neocat.token` | `NEOCAT_TOKEN` | 空 |
| `neocat.queue.capacity` | `NEOCAT_QUEUE_CAPACITY` | `10000` |
| `neocat.max.nodes.per.tree` | `NEOCAT_MAX_NODES_PER_TREE` | `2000` |
| `neocat.batch.size` | `NEOCAT_BATCH_SIZE` | `100`（上限 200） |
| `neocat.max.batch.bytes` | `NEOCAT_MAX_BATCH_BYTES` | `786432`（768 KiB） |
| `neocat.gzip.threshold.bytes` | `NEOCAT_GZIP_THRESHOLD_BYTES` | `65536`（64 KiB） |
| `neocat.flush.interval.millis` | `NEOCAT_FLUSH_INTERVAL_MILLIS` | `1000` |
| `neocat.send.timeout.millis` | `NEOCAT_SEND_TIMEOUT_MILLIS` | `3000` |

```bash
export NEOCAT_ENDPOINT=http://neocat.internal:8080/api/v1/ingest
export NEOCAT_SERVICE_NAME=neocat
export NEOCAT_INSTANCE_ID=node-1
# 或 java -Dneocat.endpoint=http://neocat.internal:8080/api/v1/ingest \
#         -Dneocat.service.name=neocat -Dneocat.instance.id=node-1 -jar application.jar
```

缺少必需配置、地址非法或配置读取失败时，仅输出一次不含凭据的警告并降级为 no-op，
不创建发送线程，不因每次打点反复尝试初始化。非法/非正数/溢出的数值参数回退默认值。
降级状态下 `newTransaction()` / `newRemoteCall()` 仍返回可安全完成的句柄。
`shutdown()` 不触发懒初始化，重复调用无效，后续打点不会自动重建客户端。
需要显式重新读取配置时可调用 `NeoCat.init()`；这是受控重初始化，不是环境热更新。

以下显式配置仅为可选方式；环境变量已配置时可删除 `ClientConfig` 与 `NeoCat.init(config)`，
直接调用同样的静态记录方法：

```java
ClientConfig config = ClientConfig.builder()
        .endpoint("http://neocat.internal:8080/api/v1/ingest")
        .serviceName("order")
        .instanceId(System.getenv().getOrDefault("HOSTNAME", "unknown"))
        .queueCapacity(10_000)
        .batchSize(100)
        .flushIntervalMillis(1000)
        .token(System.getenv("NEOCAT_TOKEN"))
        .build();

NeoCat.init(config);                     // 内置 JDK HttpClient 发送器

Transaction tx = NeoCat.newTransaction("URL", "POST /orders");
try {
    // 业务逻辑
    tx.setStatus(Transaction.SUCCESS);
} catch (Exception e) {
    tx.setStatus(e);                    // → status=ERROR + exception_name / message / stack
} finally {
    tx.complete();                      // duration 自动测量
}

NeoCat.logEvent("business", "order-created", Event.SUCCESS);
NeoCat.logMetric("order.amount", 128.5, Map.of("city", "上海", "channel", "app"));
NeoCat.logJvmHeartbeat();                // 显式 MXBean 采样；不启动后台定时器
RemoteCallHandle call = NeoCat.newRemoteCall("neocat-peer", "RPC", "GET /api/services");
// ... 执行调用后设置状态，再完成记录
call.complete();                         // → 依赖边
NeoCat.shutdown();                       // 尽力 flush，上限取 sendTimeoutMillis
```

`setStatus(e)` 与 `setStatus(Transaction.FAILURE)` + `setException(e)` 等价，供示例直接使用；
传 `null` 不改变状态（避免把成功的调用记成失败）。

SDK 契约（一期）：

采集期按 CAT 的 Context / MessageTree / Transaction 职责划分：线程绑定 `TraceContext`，
由它维护事务栈与当前树，并通过 `start/add/end` 挂接、回退和投递；`LocalMessageTree`
只保存元信息与根消息，`Transaction` 保存自身状态、耗时、子消息和所属 Context。
Event/Metric/Heartbeat 作为原子消息挂到栈顶；无事务时独立成树。
采集期不保存 Protobuf Builder 或平铺协议节点列表，仅在投递时非递归展开普通消息树，
生成兼容的 `nodes + parent_node_id`。根完成后重置树并复用 Context；clear/detach 移除线程绑定。
迟到句柄通知原 Context，但不允许回退其后续新树的栈；显式 detach 后可在异步回调结束原事务，
不隐式将工作线程打点加入原树。

| 项 | 要求 |
|---|---|
| 发送失败 | **不抛业务异常**，本地丢弃并计数（`NeoCat.stats()` 可观测，后台线程 60s 窗限流输出脱敏 `WARN`） |
| 队列满 | 丢弃，`NeoCat.dropped()` / `NeoCat.stats()` 可观测 |
| 刷新线程 | 单守护线程，队列达 `batchSize` 立即唤醒 + 定时兜底双触发；发送与停机均按树数（≤200）和字节数（≤`maxBatchBytes`）双维度切批 |
| 幂等 | `message_id` 由 SDK 生成（默认 `<trace_id>-<root_node_id>`） |
| Trace 关联 | 推荐通过 W3C `NeoCat.injectTrace` / `NeoCat.extractTrace` 自动透传 `traceparent` 与 `tracestate`（`neocat=p:<parentMessageId>[;r:<rootMessageId>]`）；手工关联可用 `NeoCat.attachTrace(traceId, callerNodeId[, parentMessageId[, rootMessageId]])` |
| 停机 | `shutdown(timeout)` 尽力发送，超时放弃；无参版本用 `sendTimeoutMillis` 作上限 |
| 传输 | `HttpMessageSender`（JDK `HttpClient`）：`POST` + `application/x-protobuf`，超阈值自动 `Content-Encoding: gzip`，令牌走 `X-NC-Token`，解析 `IngestResponse` 回执；非 2xx / 网络失败抛异常由 SDK 吞掉并计数；**不重试** |

`NeoCat.init(config, sender)` 供自定义传输使用；另有显式覆盖 service/instance 的重载。
`ClientConfig` 是不可变配置类（Lombok `@Builder` 构建），初始化时取一次性快照，
初始化后运行参数不再变化；要换参数只能重新 `NeoCat.init()`。
显式传入无效配置会拒绝初始化并保留原客户端。
重初始化会尽力 flush 并关闭旧客户端；旧 Transaction/RemoteCall 句柄仍绑定旧客户端，
不能在完成时泄漏到新客户端。记录句柄上的 `setStatus()` / `complete()` 仍是实例方法，
与 Cat 相同：静态的是 SDK 入口，不是每条记录自身的状态。

Trace 通过线程局部变量保存，`NeoCat.attachTrace(root, parent)` 只影响当前线程；
在线程池中必须在 `finally` 调用 `NeoCat.clearTrace()`；它同时丢弃当前线程未完成的本地树并计数，避免污染后续请求。
采用 CAT 风格的本地范围栈：顶层 Transaction 开始一棵树，子 Transaction/Event/RemoteCall/Metric/Heartbeat
挂到当前范围，子事务结束不发送，顶层结束后整树入队。`nodes` 是全部层级的平铺列表，父子关系用已有
`parent_node_id` 表示。没有活动事务时，Event 等仍独立成单节点树。创建时间为节点 timestamp，耗时用单调时间测量。

父事务耗时包含子事务耗时，报表分别统计每个节点，不扣减或重复递归计数。父事务先结束时回退栈，未完成后代标记
`INCOMPLETE`；迟到或重复 complete 不影响新树。Trace payload 与 HTTP span 的可空 `parentNodeId` 保留层级。
旧的无父节点数据仍按平铺方式读取。根事务创建前调用 `attachTrace(root, parent)`，根创建后不会改写其上游关系。

不自动跨线程传播本地范围。Servlet 异步移交用 `NeoCat.detachTrace()` 解绑原线程但保留句柄所持有的树，
后续完成回调可结束原树；任意异步业务线程打点不会隐式加入原树。节点数默认上限 2000，可用
`neocat.max.nodes.per.tree` / `NEOCAT_MAX_NODES_PER_TREE` 或 Builder 的 `maxNodesPerTree()` 调整；
超限整树丢弃计数，不借用 CAT 截断续树协议。

### 8.3 client-java-spring（Spring 接入，可选）

SDK 核心保持零框架依赖；Spring 应用另引 `neocat-client-java-spring`，它只放粘合代码，
Spring 与 Servlet 依赖都是 `provided`，由使用方容器提供。

SDK 直接读取上节的环境变量或 JVM 参数，不使用 `neocat.sdk.*`，不创建 `NeoCat` Bean，
也不从 `spring.application.name` 推断服务名。Spring 配置仅用于 Web 拦截规则：

```properties
neocat.web.exclude-patterns=/actuator/**,/error,/favicon.ico
```

```java
// 业务代码里什么都不用写：请求进来即产生 URL Transaction
```

| 自动装配 | 条件 | 作用 |
|---|---|---|
| `NeoCatSdkConfiguration` | Spring 应用启动 | 注册 JVM 关闭钩子，调用静态 `NeoCat.shutdown()` |
| `NeoCatWebConfiguration` | Servlet Web 应用，`neocat.web.enabled=true`（默认） | 注册 `NeoCatWebInterceptor`（路由模板命名、入站 `extractTrace`、可选 SLF4J MDC `neocat.traceId` 与 `neocat.messageId`） |
| `NeoCatHeartbeatConfiguration` | `neocat.heartbeat.enabled=true`（默认） | 后台守护线程定时触发 `NeoCat.logJvmHeartbeat()`（默认 60s） |
| `NeoCatFeignConfiguration` | 类路径存在 `feign.Client` 且开启 | 代理 OpenFeign `Client`，生成 `REMOTE_CALL` 并 `injectTrace` |
| `NeoCatSqlConfiguration` | 类路径存在 `javax.sql.DataSource` 且开启 | CAT 风格 JDBC 代理 + SQL 归一化 + `SQL.Method` / `SQL.Database` 子事件 |
| `NeoCatRedisConfiguration` | 类路径存在 `RedisConnectionFactory` 且开启 | 代理 Redis 连接，记录 `TRANSACTION("CACHE", "Redis.<CMD>")` |
| `NeoCatKafkaConfiguration` | 类路径存在 `spring-kafka` 且开启 | 生产 `Kafka.Producer`（`<topic>`），消费 `Kafka.Consumer` / `Kafka.Latency`（`<topic>:<group>`） |
| `NeoCatRocketMqConfiguration` | 类路径存在 `rocketmq-client` 且开启 | 挂载收发 Hook，生产 `<topic>`、消费与延迟 `<topic>:<group>` |
| `NeoCatLogbackConfiguration` / `NeoCatLog4j2Configuration` | 类路径存在对应日志框架且开启 | 自动挂载错误日志 Appender（仅 `ERROR`/`FATAL`，双重防递归守卫，免疫 `com.neocat.*`） |

**构建与发布规范**：
- `client-java` 与 `client-java-spring` 保持独立 POM，分别通过 `-f` 构建（先安装 `client-java`，再构建 `client-java-spring`），打包阶段均附带 `-sources.jar`。正式发版须遵循 SemVer（禁止生产依赖 `SNAPSHOT`）。
- **自监控接入（`neocat-backend`）**：后端已在 `backend/pom.xml` 引入 `neocat-client-java-spring`，并在 `backend/src/main/resources/application.properties` 配置防递归边界：`neocat.web.exclude-patterns` 排除 `/api/v1/ingest` 与 `/api/v1/ingest/**`，`neocat.instrumentation.sql.enabled=false` 避免 ClickHouse 落库与定时锁线程自激循环。现场开启自监控只需在启动命令提供 `NEOCAT_ENDPOINT`、`NEOCAT_SERVICE_NAME`、`NEOCAT_INSTANCE_ID`（及可选 `NEOCAT_TOKEN`）；未配置时 SDK 自动降级为 no-op。

拦截器与手写打点的等价关系：

```java
Transaction t = NeoCat.newTransaction("URL", name); // preHandle
try {
    return handler.handle(request, response);      // 后续拦截器 + 控制器
} catch (Exception e) {
    t.setStatus(e);                                // afterCompletion 的 ex
} finally {
    t.complete();                                  // afterCompletion 末行
}
```

约束：

- **白名单两层**：路径级 `neocat.web.exclude-patterns` 由 MVC 匹配，那条路径根本不进拦截器；
  请求级 `neocat.web.exclude-headers`（默认 `X-NeoCat-Skip`）供业务给单条请求打「不观测」标记。
- **只记一次**：只在 `REQUEST` 分发上建 Transaction；异步与错误页转发沿用同一实例。
- **不改结果**：拦截器不改写响应、不吞业务异常；记录自身的异常一律吞掉。
- **失败判定**：异常冒泡到 MVC 时按异常；异常已被 `@ExceptionHandler` 消化时按响应码 ≥ 400。
- **路由模板命名**：优先使用 Spring MVC 的 `HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE`（如 `GET /api/orgs/{id}`）防路径参数高基数，未命中时回退为不含查询串的请求 URI。
- **Trace 清理**：完成回调与异步移交时清理当前线程的 Trace；不自行引入未约定的 Trace 请求头。
- **关闭钩子**：JVM 退出或 Spring 上下文销毁时尽力 flush；上下文销毁时移除自身 JVM 钩子，避免重复注册泄漏。
- 业务需要补充子节点时，用 `NeoCatWebInterceptor.currentTransaction(request)` 取当前记录。

## 9. 上报侧验收（对应 PRD 02 §11）

| PRD 验收 | 实现点 |
|---|---|
| 相同树重试不增加任何统计与取样 | §6 幂等表 `DUPLICATE` 分支 |
| 同 ID 不同内容被拒绝并留质量异常 | §6 `ID_CONFLICT` + `nc_quality_event` |
| 队列满业务快速返回、平台不等消费 | §7 接收线程只 offer |
| 过期树整棵拒绝、不出现部分域 | §4 时间校验在入队前，整棵原子 |
| 单 Analyzer 异常不阻断其他 | §7 每域独立 try/catch |
| 部分本地树缺失时 Trace 有明确缺失节点 | 02 文档 §7 组装算法 |
| 7 天后汇总可查、原始树不可打开 | ClickHouse TTL 7d on `nc_raw_tree` |
