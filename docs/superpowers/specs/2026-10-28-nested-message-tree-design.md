# CAT 风格本地嵌套 MessageTree

## 已确认目标

同一线程中的顶层 Transaction 对应一棵本地 MessageTree，所有子 Transaction、Event、RemoteCall、Metric、Heartbeat 挂到当前范围；根完成时整树入队。用户已确认采用该模型，并要求核心逻辑严格参考 GitHub CAT。保持静态 NeoCat API 和已有 Protobuf 字段号；不连接真实中间件、不更改既有暂存状态、不提交或推送。

## 源码依据（固定版本）

参考仓库 `dianping/cat`，提交 `e815e74d4c2dd74edac831241f1253fcc7d25381`：

- [DefaultTraceContext](https://github.com/dianping/cat/blob/e815e74d4c2dd74edac831241f1253fcc7d25381/cat-client/src/main/java/com/dianping/cat/message/context/DefaultTraceContext.java)：`start` 将事务加入父事务并入栈；`add` 将 Event 等记录挂到栈顶，无事务时直接提交；`end` 回退到指定事务，栈空后提交。
- [DefaultTransaction](https://github.com/dianping/cat/blob/e815e74d4c2dd74edac831241f1253fcc7d25381/cat-client/src/main/java/com/dianping/cat/message/internal/DefaultTransaction.java)：创建时绑定上下文并开始事务；保留创建时间，以单调时间测量耗时；完成时通知上下文。
- [旧版 DefaultMessageManager](https://github.com/dianping/cat/blob/e815e74d4c2dd74edac831241f1253fcc7d25381/lib/java/src/main/java/com/dianping/cat/message/internal/DefaultMessageManager.java)：验证线程局部栈及 start/add/end 的一致语义，另包含超过 2000 节点或跨小时的 truncateAndFlush。
- [TransactionAnalyzer](https://github.com/dianping/cat/blob/e815e74d4c2dd74edac831241f1253fcc7d25381/cat-consumer/src/main/java/com/dianping/cat/consumer/transaction/TransactionAnalyzer.java)：遍历从整棵树提取的 Transaction，各自计数并使用自身总耗时，不扣减子事务耗时。

采集内存模型与生命周期职责按该版本 CAT 的 Context / MessageTree / Transaction 划分；不引入 CAT 依赖，不声称完整复制 CAT 协议、采样、ForkedTransaction 或截断协议。

## 客户端职责与边界

- `TraceContext` 对应 CAT `DefaultTraceContext`，由 `NeoCatClient` 的 ThreadLocal 持有；Context 管理当前树、事务栈与节点上限，集中实现 `start/add/end`，投递后清理当前树与栈并复用 Context。上游 root/parent 关联保留至显式 clear/detach，已创建树的关联不随后续 attach 改写。
- `LocalMessageTree` 对应 CAT `DefaultMessageTree`，只保存树元信息和根消息，不持有事务栈、不处理事务结束。投递时非递归前序展开普通消息对象，通过现有 `parent_node_id` 编码为不可变 Protobuf；Builder 只作局部构造，不持有协议节点列表或节点位置索引。
- `Transaction` 直接保存普通字段、单调计时起点、子消息和所属 `TraceContext`；`complete()` 通知原 Context，不重新查询线程上下文。删除原先重复承载状态的 `ClientSpan`。`RemoteCallHandle` 委托同一套 Transaction 范围生命周期，保留 REMOTE_CALL 协议类型及下游标识。原子 Event/Metric/Heartbeat 使用 `AtomicMessage`，打点时复制标签，投递时生成协议载荷。
- Event 等原子记录在调用时挂到栈顶；没有活动范围时独立单节点成树。所有节点按创建顺序保留，完成顺序不改变层级。
- 子节点结束仅回退当前范围，根节点结束后将不可变 Protobuf 快照入队一次；重复完成不重复提交。
- 父节点先结束时，参考 CAT 的回退栈行为；本实现对未完成后代增加明确的 `INCOMPLETE` 状态及 `neocat.incomplete=true` 标签，避免伪报成功。迟到句柄不会关闭之后创建的新树。
- 失败节点不自动改变父节点状态。父耗时为包含子调用的 inclusive duration；子耗时单独统计，不能将父子耗时相加解释为端到端耗时。
- `clearTrace()` 丢弃当前线程 Context 的未完成树并计入 dropped，移除线程绑定；`detachTrace()` 仅解绑，保留句柄所持有的原 Context 用于 Servlet 异步结束，不隐式跨线程复制栈。投递或丢弃时迭代清理子引用，迟到句柄不能回退同一 Context 后续新树的栈。
- Spring 同步请求自动成为根范围；异步移交解绑原线程，原句柄可在完成回调结束。**不支持自动把任意工作线程中的打点挂回请求树**；CAT 的显式 fork/attach API 不在本次范围内。
- 根创建时捕获上游 root/parent message ID。`attachTrace` 须在根创建前调用，不在根完成时重新取另一请求的上下文。
- 本地活动树默认上限 2000 节点（`ClientConfig.maxNodesPerTree`、Builder、`neocat.max.nodes.per.tree` / `NEOCAT_MAX_NODES_PER_TREE`）。超限整棵丢弃且计数，不发送悬空父节点。与 CAT 的截断并发送续树有意不同：NeoCat 没有 `RemoteCall/Next` 连续片段统计契约，不能直接照搬而重复统计根事务。
- 不自动结束长事务，不新增后台超时扫描器；未 complete 的根只会在 clear/shutdown 或节点超限时丢弃，业务必须 finally complete。弱引用活动 Context 注册表支持 shutdown 释放其他线程及异步解绑的树，但不延长已释放线程/请求的树生命周期。队列上限仍按完整树计数；不因嵌套引入业务阻塞。

## 服务端

- 原协议仍是 `repeated Node` + `parent_node_id`，不是仅第一层节点列表。所有层级在列表中各出现一次，分析器遍历全部节点即可，无需递归二次计数。
- `TreeValidator` 两遍索引与迭代拓扑校验：拒绝悬空父节点、自引用、环、非范围节点作为父节点；允许 Transaction/RemoteCall 作为父节点及乱序传输。保留旧平铺多根记录的兼容性。
- 报表按节点时间落桶，各层 Transaction/Event/Problem/依赖独立统计；不新增 exclusive time 指标。
- 新增 Trace 归档分析域，经 `RealtimeConsumer` 独立扇出。原先生产消费链路没有调用原始树存储，本次补齐接收后的实际归档，而不只修改一个未被调用的模型。
- analysis 通过现有 `trace::trace` 具名接口依赖存储契约，映射用 MapStruct；模块边界测试必须通过，不新增反向依赖。
- `TraceNode` 与 JSON payload 保留 `parentNodeId`、远程下游标识；旧 JSON 缺字段按 null 读取。无需 ClickHouse DDL 变更，仍存现有 payload 列。
- HTTP span **兼容性新增**可空 `parentNodeId`，保留原有 spans 平铺数组与跨服务 children；父 ID 指向同一 MessageTree 的节点。旧 span 字段不删除、不改名。
- 远程下游缺失占位使用显式 downstreamService，兼容旧 CALL 名称回退；本地嵌套不重定义跨服务父子关系。

## 前端

Trace 原始 spans 通过 parentNodeId 建索引并迭代深度优先展开，缩进展示多层调用；旧平铺记录按深度 0 展示。历史孤儿/环安全降级且不漏行。Event 无耗时语义显示横线，不伪造 0ms。跨服务 children 的现有递归展示保持不变。

## 离线验证范围

覆盖多层/兄弟 Transaction + Event、RemoteCall/Metric/Heartbeat、创建顺序、根完成前不发送、异常独立、漏 complete 与迟到句柄、线程隔离、异步 detach、clear、超限整树丢弃、深层树校验、原始归档与 JSON 读回、MapStruct HTTP 字段、所有层级统计一次、归档失败域隔离、Spring 请求范围、OpenAPI、组件扫描与模块边界，以及前端真实 SFC 的嵌套展开绑定。

MySQL / ClickHouse / Apollo / 真正 HTTP 上报端口与 Servlet 异步容器联调仍为 NOT_RUN；离线 Mock 证据不能替代现场验收。

### 本次执行结果

- IDEA 项目编译通过；Spring SDK 未纳入 IDEA 内容根，独立 Maven 编译/测试验证，不把 IDE 跳过视为通过。
- SDK 离线全量 88 条、Spring SDK 33 条通过；新增覆盖 2000 层构树、跨线程停机释放与配置失败 no-op。
- 后端嵌套/校验/归档/Trace/HTTP/模块边界/组件扫描/OpenAPI 最终定向回归 104 条通过；包括真实 Protobuf 编解码、真实存储适配器行映射与 JSON 读回（只有查询端口用 Stub，无真实 ClickHouse），以及历史省略 rootMessageId 的兼容映射。
- 后端全量 1424 条执行后仍有 4 条失败，全部在未改动的 `ApiExceptionHandlerLoggingSpec`，为 4xx 日志包含敏感异常消息/堆栈的断言；不在本次修改日志处理器或放宽断言。
- 前端 178 条单测、47 个 mock 动线检查点、类型检查及生产构建通过。浏览器实际检查 mock Trace，多层缩进与 Event 无耗时展示生效，无运行时报错；不算真实后端联调。
- HTTP 端点、错误码与两端 Protobuf 生成物一致；`git diff --check` 通过。全仓编码规范检查仍受原有后端测试 6 处全限定类型引用阻断（AlertEvaluationJobSpec 2 处、PreviewSpec 4 处），本次未混改。

### Context 职责重构后的复验

- IDEA 项目编译通过，相关文件 inspections 无错误；保留既有刷新循环 sleep、公开方法未使用，以及辅助类可改 record / boolean 条件取反等提示（仓库禁止 record，不据此改写）。当前 IDE MCP 未暴露 terminal 工具，Maven 与仓库脚本通过 shell 执行；类型解析证据仍来自 IDEA 编译与 inspections。
- SDK `clean test install` 全量 **96 条通过**；含 6 条 `TraceContextSpec`、2 条重写的 `LocalMessageTreeSpec` 和 12 条原嵌套回归。覆盖 Context 复用、消息对象子关系、单节点 add、父提前结束、同 Context 的迟到句柄、超限后重新开树、序列化失败后清理，以及 2000 层正常完成/父提前完成的非递归平铺和引用释放。
- 使用本次本地安装的 SDK，Spring SDK `clean test` **33 条通过**；仍为 MockMvc/离线规格，不代表真实 Servlet 异步容器联调。
- 19 个 Protobuf 生成类逐字节一致，`git diff --check` 通过。全仓编码规范检查仍只报告前述既有 6 处后端测试全限定类型引用，本次未修改这些文件。
- 本轮仅改客户端采集职责和对应文档/测试，未改后端或前端，未重跑其全量测试；上述后端/前端结果属于前次贯通验证，不作为本轮新证据。真实中间件及 HTTP 上报鉴权缺口状态不变。
