# NeoCat 静态 SDK 与环境配置设计

## Steps

- [x] 将 SDK 公开记录入口改为 Cat 风格静态 API，保留协议与队列语义。
- [x] 实现 SDK 主动读取 JVM 参数/环境变量、懒初始化与 no-op 降级。
- [x] Spring 自动装配仅注册 MVC 拦截器和 JVM 关闭钩子。
- [x] 同步静态调用测试、生命周期/配置回归和技术文档。

## 已确认的范围

用户明确选择所有 SDK 记录入口静态化，包括 Transaction、Event、Metric、Heartbeat、
JVM Heartbeat、RemoteCall，以及 Trace 关联、队列观测和生命周期 API。
SDK 自行读取环境配置，首次记录时懒初始化；缺配置时降级，不向业务抛出初始化异常。
用户不需要新 worktree，在当前 checkout 保留所有已有修改；不执行 Git 暂存、提交、推送。

## 模块与公开 API

`NeoCat` 是私有构造器的静态门面，不再提供 `create()` 或 NeoCat 实例。
所有记录仍通过包内 `NeoCatClient` 组装、排队和发送，协议继续来自唯一 proto。
`Transaction`、`RemoteCallHandle` 是每次调用的状态句柄，`setStatus()`、`complete()`
保留实例方法；句柄绑定创建时的客户端，不能在重初始化后把旧记录发送到新客户端。

`NeoCat.init()` 可主动重新读取环境配置；`init(config)` 提供显式配置，
`init(config, sender)` 与服务/实例标识覆盖重载提供离线测试和自定义传输入口。
显式无效配置拒绝初始化并保留原客户端。重初始化尽力 flush 旧队列，关闭等待有配置上限。

## 配置

读取顺序是 JVM 系统属性、对应环境变量、默认值；空白值回退下一来源。
完整键表见 `docs/neocat-technical-design/04-ingest-protocol.md` §8.2。

- `neocat.endpoint` / `NEOCAT_ENDPOINT` 与 `neocat.service.name` / `NEOCAT_SERVICE_NAME` 必填。
- `neocat.instance.id` / `NEOCAT_INSTANCE_ID` 默认本机 IP，解析失败为 `unknown`。
- token 默认空，队列默认 10000、批次数量 100、刷新间隔 1000ms、发送超时 3000ms。
- 地址必须为没有内嵌用户名密码的 HTTP(S) URL；非法/不可读环境配置导致 no-op。
- 非正数、溢出及非数字参数回退默认值；启动后不自动重读系统属性或环境变量。
- 配置降级只输出一次不含凭据的警告，不创建 SDK 刷新线程，不反复初始化。

## 生命周期、Trace 与错误处理

并发首次访问通过双重检查锁发布单一客户端。`shutdown()` 不触发懒初始化，重复调用幂等，
停机后打点不自动复活客户端；零超时不会因 `Thread.join(0)` 无限等待。
发送失败和监控记录构造失败不改变业务结果。

Trace 关联存储为每个客户端的 ThreadLocal，只影响当前线程。
线程池使用方在 finally 调用 `clearTrace()`；不自动跨线程传播，不新增请求头契约。
最初静态门面改造不涉及本地嵌套；后续已按用户确认补齐，生命周期与边界以
[CAT 风格嵌套设计](2026-10-28-nested-message-tree-design.md) 为准。

Spring 层不再创建 NeoCat Bean、不使用 `neocat.sdk.*`，也不从 Spring 应用名推断服务。
MVC 拦截器直接调用静态 SDK，在完成及异步移交时清理当前线程关联；
路径/Header 白名单、状态码失败判定及请求不被监控短路的行为保持不变。
关闭钩子在 JVM 退出或上下文销毁时调用静态 shutdown；销毁时移除本次注册的 JVM 钩子。

## 验证边界

测试串行运行，避免静态 SDK 在规格间互相干扰。使用采集 sender 验证所有节点种类、
Trace 线程隔离、重初始化旧句柄隔离和 shutdown；配置解析用纯函数输入覆盖完整键表。
子 JVM 探针实际读取环境变量和 `-D` 参数，验证首次访问初始化与 no-op，探针不发 HTTP 请求。
Spring 使用 MockMvc 和离线上下文 runner 验证拦截器、关闭 flush 与钩子移除。

本变更不验证真实 MySQL、ClickHouse、Apollo、外部通知或真实后端上报端口。
全仓编码规范检查仍受未改动后端测试中的全限定类型引用阻塞，未把它们并入本次 SDK 修改。
