# 14｜W3C 传播、MessageTree 独立语义与 Trace 组合规范

> 适用范围：`proto/`、`client-java/`、`client-java-spring/`、`backend/`、`front/`、`docs/neocat-technical-design/06-clickhouse-schema.sql`

---

## 1. 核心设计原则

1. **`MessageTree` 是唯一独立单位**：单个服务一次请求上下文内的完整本地调用树。上报、幂等（`message_id`）、落库（ClickHouse 单行）、全部报表聚合以及监控指标抽检下钻，均以单棵独立的 `MessageTree` 为完整单位。
2. **内部语义纯净（无 `Span`，无独立 `REMOTE_CALL`）**：
   - 节点 `Kind` 为 4 种：`TRANSACTION`、`EVENT`、`HEARTBEAT`、`METRIC`。
   - 远程调用是携带可选 `remote_call` 元数据（`downstream_service` / `downstream_address` / `call_type`）的 `TRANSACTION`。
   - 全仓统一使用 `MessageTree`、`Node` / `MessageNode`、`node_id`、`nodes` 术语。
3. **纯 W3C Trace Context 边界映射**：
   - 按 W3C Trace Context Level 1（`traceparent` + `tracestate`）实现跨服务传播。
   - W3C 协议仅存在于网络传播编解码边界，不将 `span` 概念带入 NeoCat 内部领域。
4. **MQ 不做 Trace 串联**：
   - Kafka 与 RocketMQ 消费者每次消费开启独立的新 `trace_id` 与 `MessageTree`。
   - 保留 `Kafka.Producer` / `Kafka.Consumer` / `Kafka.Latency`、`RocketMQ.*` 事务记录与 `X-NC-Send-Time`（仅用于单跳端到端延迟计算）。
5. **Trace = 多棵 `MessageTree` 的 Tree Merge 组合**：
   - 标识划分：`trace_id`（32-hex 全链路聚合主键）、`message_id`（单棵树全局幂等键，默认 `<trace_id>-<root_node_id>`）、`parent_message_id`（跨服务调用时的直接来源上游 `MessageTree` ID，入口树或上游非 NeoCat 时为空）、`caller_node_id`（16-hex，触发本次调用的上游 `TRANSACTION` 节点的 `node_id`）、`node_id`（16-hex，树内每个消息节点唯一 ID）。
   - `TraceAssembler` 优先按 `(parent_message_id, caller_node_id)` / `caller_node_id == 上游 Transaction.node_id` 将整棵下游 `MessageTree` 直接嵌入上游对应调用节点下方；当 `caller_node_id` 缺失或经非 NeoCat 代理未命中时按 `parent_message_id` 回退挂至来源树根节点下，并精准挂接 `MISSING` / `EXPIRED` 占位子树。
6. **前后端双入口分离**：
   - **监控指标抽检入口**：`GET /api/message-trees/{messageId}` → `/message-trees/:messageId` —— 只查并展示当前服务的独立 `MessageTree`（支持一键跳转完整 Trace）。
   - **独立 Trace 查询入口**：`GET /api/traces/{id}` → `/trace` 与 `/trace/:traceId` —— 组装并展示完整跨服务组合调用树（支持反向钻入任意服务的单服务 `MessageTree`）。

---

## 2. 传播边界与 W3C 映射规范

### 2.1 Header 常量（`TraceHeaders`）

| 常量 | Header 名 | 语义 |
|---|---|---|
| `TRACEPARENT` | `traceparent` | W3C Trace Context 主头，固定 55 字符：`00-<32hex trace_id>-<16hex caller_node_id>-<2hex flags>` |
| `TRACESTATE` | `tracestate` | W3C 多厂商扩展状态，逗号分隔的 `key=value` 列表，最多 32 项 |
| `SEND_TIME` | `X-NC-Send-Time` | 仅 MQ 单跳发送时间戳（epoch millis），用于计算 `Kafka.Latency` / `RocketMQ.Latency`，不参与 Trace 传播 |

### 2.2 W3C ↔ NeoCat 边界映射

| 方向 | W3C 字段 | NeoCat 内部语义 |
|---|---|---|
| 出站 `injectTrace` | `traceparent` 第 2 段（32-hex） | 当前 `MessageTree.trace_id` |
| 出站 `injectTrace` | `traceparent` 第 3 段（16-hex） | 栈顶当前 `Transaction`（例如 OpenFeign 的 `CALL` Transaction）的 `node_id` |
| 出站 `injectTrace` | `traceparent` 第 4 段（2-hex flags） | 有上游时原样透传；新建链路默认 `01`（注意：NeoCat 始终全量采集本地树，不因上游 `00` 丢弃统计，也不擅自改写下游采样位） |
| 出站 `injectTrace` | `tracestate` | 头部写入 `neocat=p:<message_id>`（替换旧 `neocat` 条目）；有上游有效 `traceparent` 时保序透传其他厂商条目；上游 `traceparent` 缺失或非法时丢弃旧厂商条目，仅写当前 `neocat` 条目 |
| 入站 `extractTrace` | `traceparent` 第 2 段（32-hex） | 绑定为本棵 `MessageTree.trace_id` |
| 入站 `extractTrace` | `traceparent` 第 3 段（16-hex） | 绑定为本棵 `MessageTree.caller_node_id` |
| 入站 `extractTrace` | `tracestate` 中 `neocat` 项 | 提取 `p:` 绑定为 `MessageTree.parent_message_id`（复合 ID 前缀与 `trace_id` 不一致时忽略，防跨链路污染） |

### 2.3 W3C 校验与容错硬规则

- `traceparent` 仅接受小写十六进制 `0-9a-f`；大写 `A-F` 视为非法。
- `version == "ff"` 视为非法；`version == "00"` 总长必须严格等于 55；`version > "00"` 且总长 > 55、第 56 字符为 `-` 时向前兼容解析前 55 字符，出站仍按 `00` 写出。
- `trace_id`（32-hex）禁止全 0；`caller_node_id`（16-hex）禁止全 0。
- 任一规则不满足时：整体忽略入站 `traceparent` 与 `tracestate`，开启一条全新的 `trace_id`。
- HTTP 接收端若有多个同名 `tracestate` 头，按 `,` 合并后解析；最多保留 32 项，超限从右侧截断。

---

## 3. 上报协议与 ClickHouse 存储

### 3.1 `proto/neocat/ingest/v1/ingest.proto`

`MessageTree` 定义（编号 `4` 为保留位）：

```protobuf
message MessageTree {
  reserved 4;
  reserved "root_message_id";

  string service_name      = 1;  // 服务唯一标识；同名即同一服务
  string instance_id       = 2;  // 通常为 IP，不强制格式
  string message_id        = 3;  // 全局唯一；树级幂等键（SDK 默认 <trace_id>-<root_node_id>）
  string parent_message_id = 5;  // 可选：跨服务调用时的直接来源（上游）MessageTree message_id（入口树或上游非 NeoCat 时为空）
  int64  tree_timestamp    = 6;  // 树内最早节点事件时间（epoch millis）
  repeated Node nodes      = 7;
  string trace_id          = 8;  // 跨服务全链路标识（W3C 32 位小写 hex）
  string caller_node_id    = 9;  // 触发本次调用的上游 Transaction node_id（W3C 16 位小写 hex；入口树为空）
}
```

`Node` 与 `Kind` 定义（`Kind` 编号 `5` 为保留位）：

```protobuf
message Node {
  string node_id        = 1;  // 树内唯一节点 ID（SDK 生成 W3C 16 位小写 hex）
  Kind   kind           = 2;
  string category       = 3;  // URL / SQL / CALL / CACHE / RPC / business / jvm / 指标名
  string name           = 4;
  string status         = 5;  // "0" 表示成功；其他值（含 "ERROR"）为非成功
  int64  timestamp      = 6;  // 事件时间（epoch millis）
  int64  duration_ms    = 7;  // 仅 TRANSACTION 有意义
  string parent_node_id = 8;  // 树内父节点 node_id；根节点为空

  MetricValue   metric      = 9;   // kind = METRIC
  Heartbeat     heartbeat   = 10;  // kind = HEARTBEAT（JVM）
  RemoteCall    remote_call = 11;  // kind = TRANSACTION 且为远程调用时填写
  ExceptionInfo exception   = 12;  // kind = TRANSACTION / EVENT 非成功时填写

  map<string, string> tags = 13;
}

enum Kind {
  reserved 5;
  reserved "REMOTE_CALL";

  KIND_UNSPECIFIED = 0;
  TRANSACTION      = 1;  // 有起止耗时的本地/远程事务；category 决定 Problem 慢类归属，带 remote_call 时产出依赖边
  EVENT            = 2;  // 无耗时语义：不产出分位
  HEARTBEAT        = 3;  // 仅 JVM
  METRIC           = 4;
}
```

### 3.2 ClickHouse DDL（`06-clickhouse-schema.sql`）

- **`neocat.nc_raw_tree`**：
  - 核心列：`service`、`instance`、`trace_id String`、`message_id String`、`parent_message_id String DEFAULT ''`、`caller_node_id String DEFAULT ''`、`tree_timestamp DateTime64(3, 'UTC')`、`fingerprint FixedString(64)`、`payload String`、`ingested_at DateTime`。
  - 排序键：`ORDER BY (trace_id, tree_timestamp, message_id)`。
  - 点查优化：当 `message_id` 为 `<32hex>-<16hex>` 形态时，单树查询可直接提取前 32 位作为 `trace_id` 条件（`WHERE trace_id = ? AND message_id = ?`），直接命中主键第一列。
- **`neocat.nc_trace_relation`**：
  - 核心列：`trace_id String`、`message_id String`、`parent_message_id String DEFAULT ''`、`caller_node_id String DEFAULT ''`、`service`、`instance`、`tree_timestamp DateTime64(3, 'UTC')`、`root_node_start DateTime64(3, 'UTC')`、`status`。
  - 排序键：`ORDER BY (trace_id, tree_timestamp, message_id)`。

---

## 4. 后端领域与 HTTP API 契约（双入口）

### 4.1 入口 1：单服务 `MessageTree` 查询（监控指标抽检下钻）

- **端点**：`GET /api/message-trees/{messageId}`
- **行为**：只读指定 `messageId` 的单棵本地 `MessageTree`；不拉取其他服务树、不做跨服务合并。树已过期返回 `410 TRACE_EXPIRED`，从未收到返回 `404 TRACE_NOT_FOUND`。
- **响应 DTO（`MessageTreeResponse`）**：

```json
{
  "messageId": "4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
  "parentMessageId": "",
  "callerNodeId": "",
  "service": "order",
  "instance": "10.0.0.8",
  "treeTimestamp": 1765450000000,
  "expired": false,
  "nodes": [
    {
      "nodeId": "00f067aa0ba902b7",
      "parentNodeId": null,
      "kind": "TRANSACTION",
      "category": "URL",
      "name": "POST /orders",
      "status": "0",
      "durationMs": 120,
      "detail": "",
      "timestamp": 1765450000000,
      "downstreamService": null
    }
  ]
}
```

### 4.2 入口 2：跨服务组合 `Trace` 查询（独立 Trace 入口）

- **端点**：`GET /api/traces/{id}`
- **行为**：
  - `{id}` 支持传入 32-hex `traceId`，也兼容传入 `messageId`（优先按 `traceId` 查；未命中或为 `messageId` 格式时反查/拆出 `traceId`，并在响应中返回 `focusMessageId`）。
  - `TraceAssembler` 按 `trace_id` 拉取全部留存期内 `MessageTree`，执行 **Tree Merge（move/splice）**：
    1. 为每棵 `MessageTree` 构建本地节点树（按本地 `parent_node_id` 连接），并在节点上标注其归属树元信息（`messageId`、`service`、`instance`、`treeRoot`）；同时索引所有事务节点 `Map<nodeId, TraceNode>`。
    2. 对每棵树的根节点，若 `caller_node_id` 命中上游索引中的某个节点，则将整棵下游本地树**直接移接（move）**到该上游节点的 `children` 中；否则成为顶层森林 `roots` 的成员（兼容多根/外部网关扇出）。
    3. 遍历所有携带 `downstreamService` 的 `TRANSACTION` 节点，若其 `children` 中不存在来自其他 `messageId` 的下游子树，则**一次性**查 `relationsByTraceId(traceId)` 按 `caller_node_id` 精确区分 `EXPIRED` 与 `MISSING`，并在该调用节点下直接挂载占位节点（彻底消除循环 N+1 查库与多次调用同下游的误判）。
    4. 防护上限：单次组装最多合并 200 棵树 / 20,000 个节点，超限截断并置 `truncated = true`。
- **响应 DTO（`TraceResponse` 与递归 `TraceTreeNodeDto`）**：

```json
{
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736",
  "focusMessageId": "4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7",
  "expired": false,
  "missingTrees": 1,
  "expiredTrees": 0,
  "truncated": false,
  "roots": [
    {
      "nodeId": "00f067aa0ba902b7",
      "parentNodeId": null,
      "messageId": "4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7",
      "service": "order",
      "instance": "10.0.0.8",
      "kind": "TRANSACTION",
      "category": "URL",
      "name": "POST /orders",
      "status": "0",
      "timestamp": 1765450000000,
      "durationMs": 120,
      "detail": "",
      "downstreamService": null,
      "availability": "PRESENT",
      "reason": null,
      "treeRoot": true,
      "children": [
        {
          "nodeId": "b7ad6b7169203331",
          "parentNodeId": "00f067aa0ba902b7",
          "messageId": "4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7",
          "service": "order",
          "instance": "10.0.0.8",
          "kind": "TRANSACTION",
          "category": "CALL",
          "name": "POST /pay",
          "status": "0",
          "timestamp": 1765450000030,
          "durationMs": 42,
          "detail": "",
          "downstreamService": "pay",
          "availability": "PRESENT",
          "reason": null,
          "treeRoot": false,
          "children": [
            {
              "nodeId": "e91c4a008812ff03",
              "parentNodeId": null,
              "messageId": "4bf92f3577b34da6a3ce929d0e0e4736-e91c4a008812ff03",
              "service": "pay",
              "instance": "10.0.1.1",
              "kind": "TRANSACTION",
              "category": "URL",
              "name": "POST /pay",
              "status": "0",
              "timestamp": 1765450000034,
              "durationMs": 32,
              "detail": "",
              "downstreamService": null,
              "availability": "PRESENT",
              "reason": null,
              "treeRoot": true,
              "children": []
            }
          ]
        }
      ]
    }
  ]
}
```

### 4.3 分析器联动规则

- `NodeKind` 包含 `TRANSACTION`、`EVENT`、`HEARTBEAT`、`METRIC`。
- `TreeValidator`：
  - 校验 `traceId`、`parentMessageId`、`callerNodeId`（均可空，长度不超过 256）；
  - 父节点类型检查仅允许 `NodeKind.TRANSACTION`。
- `DependencyAnalyzer`：判断 `Objects.equals(node.getKind(), NodeKind.TRANSACTION)` 且 `Objects.nonNull(node.getRemoteCall())` 且 `downstreamService` 非空。
- `TransactionAnalyzer` 与 `ProblemAnalyzer`：远程调用作为 `TRANSACTION`（`category = "CALL"`）自然纳入耗时分位、`SLOW_CALL` 慢调用与异常统计。
- `FingerprintCalculator`：将 `callerNodeId` 纳入内容指纹（保持「不同 `messageId`、同业务内容 → 相同指纹」的幂等语义）。

---

## 5. 前端 UI 双入口规范

1. **路由与导航（`router.ts`、`ShellView.vue`、`service-search.ts`）**：
   - **顶栏左侧**：`NeoCat` 品牌后紧跟**服务下拉选择器**，支持模糊检索（精确 / 前缀 / 子串 / 有序子序列）及键盘上下选择。
   - **左侧边栏（`side-rail`）**：上方保留服务级 6 个监控域（`Transaction` / `Event` / `Problem` / `Host` / `Metric` / `Dependency`）。Host 的路径是 `/host`，报表类型仍是 `HEARTBEAT`。分隔线下方 `GLOBAL` 分组收纳「Trace 查询（`/trace`）」、「组织大盘（`/dashboards`）」与「告警（`/alerts`）」。
   - 单服务 `MessageTree` 路由：`/message-trees/:messageId`（`MessageTreeView.vue`）。
   - 独立 Trace 路由：`/trace` 与 `/trace/:traceId`（`TraceView.vue`，支持 `?focus=:messageId`）。
   - `SeriesView.vue` 与 `ProblemView.vue` 的抽检记录点击跳转 `/message-trees/:messageId`。
2. **单服务 `MessageTreeView.vue`**：
   - 调用 `GET /api/message-trees/{messageId}`，展示当前服务的完整本地调用树（层次缩进、耗时占比、瀑布条、异常/慢调用分级、明细）。
   - 顶部展示 `service`、`instance`、`messageId`、`traceId`、`parentMessageId`（来源 `MessageTree` 可点击直达上游单服务树）以及「查看完整跨服务 Trace →」跳转按钮。
3. **跨服务 `TraceView.vue`**：
   - 顶部提供 `traceId` / `messageId` 搜索栏与汇总条（总耗时、涉及服务数、节点总数、异常 / 缺失数、截断提示）。
   - 渲染合并后的统一树形瀑布表：
     - 下游 `MessageTree` 直接嵌在对应 `CALL` Transaction 行的下方缩进展示；
     - `treeRoot === true` 且跨服务的行高亮服务切换徽章（`RPC ↘` + 服务名 + 实例），并提供「单服务树」链接跳入 `/message-trees/:messageId`；
     - `MISSING` / `EXPIRED` 占位节点直接跟在对应的调用行下方；
     - 支持按节点/跨服务子树折叠，超过 200 行自动提供折叠保护。
4. **前端领域模型**：统一位于 `front/src/domain/message-tree.ts`（`MessageNode`、`MessageTreeModel`、`TraceTreeNodeModel`、`TraceResponseModel`）。

---

## 6. SDK 与 Spring 自动插桩规范

1. **`client-java`**：
   - `W3cTraceContext`、`W3cTraceCodec`、`TraceIds`（无锁 `ThreadLocalRandom` 生成 32-hex `traceId` / 16-hex `nodeId`，保证非全 0）。
   - `ClientMessage`：`nodeId` 使用 16-hex ID。
   - `TraceContext`：持有 `traceId`、`callerNodeId`、`parentMessageId`、`traceFlags`、`traceState`；`injectTrace` 取 `stack.peek().getNodeId()` 输出 W3C `traceparent`，并在 `tracestate` 头部写入 `neocat=p:<messageId>`（同时保序透传其他厂商条目）；`extractTrace` 解析 W3C `traceparent` + `tracestate`（含 `neocat` 项）；`currentTraceId()` 返回 32-hex `traceId`，`currentMessageId()` 返回当前活动树的 `messageId`。
   - `RemoteCallHandle`：底层构造 `Kind.TRANSACTION`（`category = "CALL"`，附带 `downstreamService` / `downstreamAddress` / `callType`）。
   - `LocalMessageTree`：`messageId = traceId + "-" + rootNodeId`；`toProtocol()` 写入 `trace_id`、`caller_node_id`、`message_id`、`parent_message_id`，并在存在 `downstreamService` 时填充 `Node.remote_call`。
2. **`client-java-spring`**：
   - `NeoCatWebInterceptor`：入站读取 `traceparent` 与多值 `tracestate`（`request.getHeaders("tracestate")` 合并），SLF4J MDC 同步写入 `neocat.traceId`（32-hex `traceId`）与 `neocat.messageId`（当前 `MessageTree` ID），结束后成对恢复原值。
   - `NeoCatFeignClient`：创建带下游信息的 `CALL` Transaction 后注入 W3C `traceparent` / `tracestate`。
   - `NeoCatKafkaProducerProxy`、`NeoCatKafkaRecordInterceptor`、`NeoCatRocketMqSendHook`、`NeoCatRocketMqConsumeHook`：各自开启独立 Transaction 并通过 `X-NC-Send-Time` 计算单跳延迟。
