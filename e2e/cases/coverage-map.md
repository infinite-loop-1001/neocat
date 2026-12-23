# NeoCat 117 条业务用例自动化覆盖映射表

> 对齐事实源：`docs/business-test-cases/README.md`（共 117 条业务用例：K01–K08、I01–I15、O01–O12、G01–G16、R01–R22、D01–D12、A01–A20、Q01–Q12）。
>
> **状态诚实声明**：本表仅标明各用例归属的测试分层与规划位置，**所有真机中间件 E2E 用例在本地尚未实跑前均为 `NOT_RUN`**。

## 运行环境与沙箱（sbx）隔离

- 套件支持在 `sbx` 沙箱内直接执行自动化测试（无头 Chromium + Playwright），避免测试依赖与浏览器产物污染宿主机环境。
- 业务后端与前端服务运行在宿主机（后端通过 IDEA MCP 启动/重启）；沙箱内禁止直接执行 `java`、`mvn` 或在 `front/` 主目录执行 `npm install`。
- 服务地址由 `e2e/helpers/e2e-config.ts` 的 `E2eConfig` 解析。`NEOCAT_TARGET=auto`（默认）时，`IS_SANDBOX=1`、`/.dockerenv`、`/run/.containerenv` 或 cgroup 显示容器则使用 `http://host.docker.internal:<端口>`，否则使用 `http://127.0.0.1:<端口>`。端口默认 API `8080`、UI `5173`，可用 `NEOCAT_API_PORT` / `NEOCAT_UI_PORT` 覆盖。显式设置 `NEOCAT_API_BASE_URL` / `NEOCAT_UI_BASE_URL` 时使用该完整地址。
- 如需安装测试脚本依赖或浏览器二进制，仅允许在独立的 `e2e/` 目录中操作。

## 覆盖分层说明

| 分层标签 | 含义 |
|---|---|
| `Phase 1 · API` | 已落地在 `e2e/tests/api/01~05` 或 `auth.setup.ts`。每个检查步骤用 `stepCheck` 标出，并通过后把步骤名记入 HTML 报告。接口用例没有页面，不截图 |
| `Phase 1 · UI` | 已落地在 `e2e/tests/ui/smoke.ui.spec.ts` 与 `reports.ui.spec.ts`。每个界面步骤用 `stepShot` 标注，并把该步结束后的整页截图挂到 HTML 报告；造数步骤用 `stepRecord` 挂上 JSON 结果 |
| `Phase 2 · API` | 规划在 Phase 2 补充（`06-dashboard-and-alert`、`07-auth-and-org-rbac`、`08-platform-config.serial`、可选 Java SDK 烟测） |
| `Offline Unit` | 已有后端 Spock / 前端脚本离线单测覆盖核心算法，真实中间件侧按需人工抽检 |
| `Manual-Isolated` | 涉及时间跨小时/跨日滚动、7 天留存过期、队列打满/中间件故障、真实外发通知或窄屏触屏人工验收，不纳入常规并发 E2E |

---

## 第一层：核心业务闭环（K01–K08，共 8 条）

| 用例 ID | 名称 | 分层 | 对应文件 / 备注 |
|---|---|---|---|
| K01 | 首次开通平台并建立测试主体 | `Phase 1 · API`（初始化）+ `Phase 2 · API`（角色/组织） | `tests/auth.setup.ts`（覆盖初始化与超管首登改密）；账号与组织准备归 Phase 2 `07` |
| K02 | 自身组织查询 → 上报 → Transaction → 取样 → Trace | `Phase 1 · API` + `Phase 1 · UI` | `02-transaction-stats.api.spec.ts`、`05-trace-and-dependency.api.spec.ts`、`smoke.ui.spec.ts` |
| K03 | 自身组织事件与异常/慢调用定位 | `Phase 1 · API` | `03-event-and-problem.api.spec.ts` |
| K04 | 自身 JVM 与成员数 Metric 健康诊断 | `Phase 1 · API` | `04-heartbeat-and-metric.api.spec.ts` |
| K05 | 隔离自身运行态依赖 → 跨服务 Trace | `Phase 1 · API` + `Phase 1 · UI` | `05-trace-and-dependency.api.spec.ts`、`smoke.ui.spec.ts` |
| K06 | 组织成员 → 大盘 → 指标卡片 | `Phase 2 · API` | Phase 2 `06-dashboard-and-alert.api.spec.ts` |
| K07 | 服务告警 → 预告警 → 手动启用 → 关闭 | `Phase 2 · API` | Phase 2 `06-dashboard-and-alert.api.spec.ts` |
| K08 | 卡片 → 组织告警 → 公式变更联动 | `Phase 2 · API` | Phase 2 `06-dashboard-and-alert.api.spec.ts` |

---

## 第二层：平台、身份与会话（I01–I15，共 15 条）

| 用例 ID | 名称 | 分层 | 对应文件 / 备注 |
|---|---|---|---|
| I01 | 初始化输入、重复初始化与时区固定 | `Phase 1 · API`（部分）+ `Phase 2 · API` | `tests/auth.setup.ts`；重复初始化 409 与时区不可改 422 归 Phase 2 `08` |
| I02 | 创建普通账号与首次改密 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| I03 | 重复账号、短口令与账号标识不变 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| I04 | 正常登录与最近访问入口 | `Phase 1 · API` + `Phase 2 · API` | `tests/auth.setup.ts`；最近访问落点归 Phase 2 `07` |
| I05 | 无效凭据与未登录访问 | `Phase 1 · API`（未登录 401）+ `Phase 2 · API` | `01-ingest-protocol.api.spec.ts`（校验 `/api/me` 匿名 401）；错密统一 `BAD_CREDENTIALS` 归 Phase 2 `07` |
| I06 | 首次改密校验与访问限制 | `Phase 1 · API`（首登改密）+ `Phase 2 · API` | `tests/auth.setup.ts`；受限会话拦截归 Phase 2 `07` |
| I07 | 多会话与单会话登出 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| I08 | 30 分钟滑动过期 | `Offline Unit` + `Manual-Isolated` | 需长时间等待或受控时钟，后端单测已验证 |
| I09 | 重置密码与全部会话失效 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| I10 | 管理员授予、取消与权限边界 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| I11 | 禁用账号的跨域影响 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| I12 | 启用账号不恢复告警收件关系 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| I13 | 慢阈值配置仅影响后续数据 | `Phase 2 · API`（串行） | Phase 2 `08-platform-config.serial.api.spec.ts` |
| I14 | 通知通道配置与可选范围 | `Phase 1 · UI`（脱敏只读）+ `Phase 2 · API`（串行） | `smoke.ui.spec.ts` 校验 4 通道卡片与脱敏；配置修改归 Phase 2 `08`（严禁真实外发） |
| I15 | 普通用户不可管理平台与账号 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |

---

## 第二层：组织、成员与权限（O01–O12，共 12 条）

| 用例 ID | 名称 | 分层 | 对应文件 / 备注 |
|---|---|---|---|
| O01 | 多根组织与多级节点 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| O02 | 同父重名、改名与父节点校验 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| O03 | 直接成员访问叶子 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| O04 | 祖先成员继承多个后代叶子 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| O05 | 多条成员路径与去重 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| O06 | 移除最后路径即时撤权 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| O07 | 恢复成员关系不恢复收件人 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| O08 | 管理员与超管没有组织旁路 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| O09 | 空叶子变非叶子 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| O10 | 有大盘或组织告警时禁止加子节点 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| O11 | 删除预览、错误确认与非叶子拒删 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| O12 | 正确删除叶子的原子级联 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |

---

## 第二层：上报、SDK 与 Trace（G01–G16，共 16 条）

| 用例 ID | 名称 | 分层 | 对应文件 / 备注 |
|---|---|---|---|
| G01 | 本地树完整上报与七域产物 | `Phase 1 · API` | `01`~`05` 组合覆盖全部七域消费产物 |
| G02 | 服务与实例自动发现及动态筛选 | `Phase 1 · API` + `Phase 1 · UI` | `02-transaction-stats.api.spec.ts`、`smoke.ui.spec.ts` |
| G03 | 同 ID 同内容重试幂等 | `Phase 1 · API` | `01-ingest-protocol.api.spec.ts` |
| G04 | 同 ID 异内容冲突 | `Phase 1 · API` | `01-ingest-protocol.api.spec.ts`（`409 / 60006`） |
| G05 | 协议、必填字段与树结构拒绝 | `Phase 1 · API` | `01-ingest-protocol.api.spec.ts`（`60001` / `60002`、空树、悬空父节点、成环、坏二进制、坏 Gzip） |
| G06 | 大小、节点数与批量上限 | `Offline Unit` + `Manual-Isolated` | 上限受 Apollo 配置影响，单测全覆盖；真机可按需压测 |
| G07 | 当前小时、上一小时与更早迟到 | `Phase 1 · API`（过期 422）+ `Manual-Isolated` | `01-ingest-protocol.api.spec.ts` 覆盖 3 小时前 `422 / 60005`；上一小时回写归跨小时专项 |
| G08 | 节点事件时间与跨桶归属 | `Phase 1 · API` | `02-transaction-stats.api.spec.ts`（按节点事件时间落桶） |
| G09 | 迟到只改报表、不补发历史告警 | `Offline Unit` + `Manual-Isolated` | 需历史分钟点与告警调度窗口配合 |
| G10 | 同 Trace 多棵本地树独立统计 | `Phase 1 · API` + `Phase 1 · UI` | `05-trace-and-dependency.api.spec.ts`（含 `parentMessageId` 隔离、同 `callerNodeId` 冲突与无 `parentMessageId` 兼容兜底） |
| G11 | 下游缺失与部分 Trace 展示 | `Phase 1 · API` | `05-trace-and-dependency.api.spec.ts`（`MISSING` 占位与 `missingTrees`） |
| G12 | Trace 过期但汇总保留 | `Manual-Isolated` | 涉及 7 天留存窗口，需受控时间或历史数据 |
| G13 | 队列满时业务继续且不补算 | `Offline Unit` + `Manual-Isolated` | 需压满上报队列，隔离压测环境执行 |
| G14 | 单分析域失败不拖垮其他域 | `Offline Unit` + `Manual-Isolated` | 需故障注入，单测已覆盖隔离机制 |
| G15 | SDK 发送失败、结束请求与停机收尾 | `Offline Unit` + `Phase 2 · API`（可选 SDK 烟测） | `client-java` 单测已覆盖；Phase 2 可补真机 SDK 跨跳烟测 |
| G16 | 上报身份凭据与浏览器会话分离 | `Phase 1 · API` | `01-ingest-protocol.api.spec.ts`（无 Cookie 可上报 + `X-NC-Token` 401 边界） |

---

## 第二层：报表、时间与指标（R01–R22，共 22 条）

| 用例 ID | 名称 | 分层 | 对应文件 / 备注 |
|---|---|---|---|
| R01 | Transaction Type → Name 交互 | `Phase 1 · API` + `Phase 1 · UI` | `02-transaction-stats.api.spec.ts`、`smoke.ui.spec.ts` |
| R02 | 多机器汇总与加权统计 | `Phase 1 · API` | `02-transaction-stats.api.spec.ts`（80×100ms + 20×500ms 精确加权校验） |
| R03 | QPS 与 Hits 切换 | `Phase 1 · API` | `02-transaction-stats.api.spec.ts`（`HITS` 趋势 + `qps` 字段） |
| R04 | 当前小时与完整历史小时 QPS | `Phase 1 · API`（当前小时）+ `Manual-Isolated` | 完整历史小时需跨整点数据 |
| R05 | 机器 Top N、other 与手动选择 | `Phase 1 · API`（实例筛选）+ `Offline Unit` | `02-transaction-stats.api.spec.ts` 覆盖 `instances=` 隔离；高基数 Top N 归压测/单测 |
| R06 | 最近 30 条取样与筛选一致性 | `Phase 1 · API` | `02-transaction-stats.api.spec.ts`（35 条上报 → 严格最新 30 条降序） |
| R07 | Event 统计与不适用项 | `Phase 1 · API` + `Phase 1 · UI` | `03-event-and-problem.api.spec.ts`（全部耗时与分位恒为 `null`）、`reports.ui.spec.ts`（Type/Name/趋势，页面无耗时列） |
| R08 | Problem 五类、重叠与名称聚合 | `Phase 1 · API` + `Phase 1 · UI` | `03-event-and-problem.api.spec.ts`；`reports.ui.spec.ts` 覆盖 exception 与 long-url 的次数和下钻 |
| R09 | 慢阈值等值边界与历史筛选 | `Phase 1 · API`（等值边界）+ `Phase 2 · API` | `03-event-and-problem.api.spec.ts` 验证 `threshold - 1 / threshold / threshold + 1` |
| R10 | 固定周期与快捷范围粒度 | `Phase 1 · API`（`RECENT_1H` + `bucket=60`）+ `Offline Unit` | 其余自然周期由 `TimeBucketResolver` 单测覆盖 |
| R11 | 桶边界、部分覆盖与实时刷新 | `Phase 1 · API` | `02-transaction-stats.api.spec.ts`（左闭右开连续桶） |
| R12 | 零值、缺数与未来时间 | `Phase 1 · API` | `02`（`NO_DATA` 为 `null`）、`04`（Metric `ZERO` 为 `0`、Heartbeat 缺字段为 `null`） |
| R13 | 日/周/月环比与分位重算 | `Offline Unit` + `Manual-Isolated` | 需跨 1/7/30 天历史数据，单测已覆盖 |
| R14 | Heartbeat 实例隔离与 Top N | `Phase 1 · API` + `Phase 1 · UI` | `04-heartbeat-and-metric.api.spec.ts`（同分钟最后值、多实例不合并、无环比）；`reports.ui.spec.ts` 在 Host 页按实例看堆内存与线程。页面叫 Host，路径 `/host`，接口仍是 `/api/reports/heartbeat` |
| R15 | Heartbeat 缺字段、累计值与指标说明 | `Phase 1 · API` | `04-heartbeat-and-metric.api.spec.ts`（20 项编目、`full-gc-count` 缺字段为 `null`） |
| R16 | Metric 总览 count 与详情导航 | `Phase 1 · API` + `Phase 1 · UI` | `04-heartbeat-and-metric.api.spec.ts`（观测次数非值求和）；`reports.ui.spec.ts` 从总览进入详情并筛选 `channel=app` |
| R17 | Metric 标签规范化、OR/AND 与清空 | `Phase 1 · API` | `04-heartbeat-and-metric.api.spec.ts`（同键 OR、跨键 AND、零匹配、400/404 边界） |
| R18 | Metric Top1000 与 other | `Offline Unit` + `Manual-Isolated` | 需超过 1000 组标签组合，单测与隔离压测覆盖 |
| R19 | Metric 跨小时重排与不可还原缺口 | `Offline Unit` + `Manual-Isolated` | 需跨整点小时与 `MERGED_OTHER` 条件 |
| R20 | Metric 数值统计与环比 | `Offline Unit` + `Manual-Isolated` | 需跨日历史数据，单测覆盖 |
| R21 | 依赖上下游方向与汇总 | `Phase 1 · API` + `Phase 1 · UI` | `05-trace-and-dependency.api.spec.ts`；`reports.ui.spec.ts` 核对下游 Calls=2、Fail%=50.00% |
| R22 | 下游缺失不影响依赖统计 | `Phase 1 · API` | `05-trace-and-dependency.api.spec.ts`（10 调 7 回仍统计 `calls=10`） |

---

## 第二层：大盘与卡片（D01–D12，共 12 条）

| 用例 ID | 名称 | 分层 | 对应文件 / 备注 |
|---|---|---|---|
| D01–D12 | 大盘 CRUD、公式校验/四则运算/除零 `isUndefined`、阈值线、多卡引用与级联删除 | `Phase 2 · API` | Phase 2 `06-dashboard-and-alert.api.spec.ts` |

---

## 第二层：告警与通知（A01–A20，共 20 条）

| 用例 ID | 名称 | 分层 | 对应文件 / 备注 |
|---|---|---|---|
| A01–A07、A12–A17、A19–A20 | 服务/组织告警 CRUD、预告警、AND/OR 与边界、启停、编辑自动关闭、公式变更/撤权联动、删除 | `Phase 2 · API` | Phase 2 `06-dashboard-and-alert.api.spec.ts` & `07-auth-and-org-rbac.api.spec.ts` |
| A08–A11 | 分钟调度窗口持续命中、缺数打断、零值参与比较 | `Offline Unit` + `Manual-Isolated` | 涉及多分钟调度等待，单测全覆盖，真机按需长跑专项 |
| A18 | 多通道分发与失败隔离（真实送达） | `Manual-Isolated` | 严禁常规 E2E 真实外发，仅在授权隔离接收端专项验证 |

---

## 第三层：跨域边界与非功能场景（Q01–Q12，共 12 条）

| 用例 ID | 名称 | 分层 | 对应文件 / 备注 |
|---|---|---|---|
| Q01 | 刷新、重新登录与重启后的持久化 | `Manual-Isolated` | 需重启服务进程验收 |
| Q02 | 越权链接、跨组织标识与过期页面 | `Phase 2 · API` | Phase 2 `07-auth-and-org-rbac.api.spec.ts` |
| Q03 | 保存失败与删除失败的原子性 | `Offline Unit` + `Manual-Isolated` | 需 DB 异常注入 / 锁验收（见 `docs/development/mysql-lock-verification.md`） |
| Q04 | 重复点击与并发修改的一致性 | `Manual-Isolated` | MySQL 双连接行锁专项验收 |
| Q05 | 汇总滚动、跨日周月与留存 | `Manual-Isolated` | 长周期数据滚动专项 |
| Q06 | 数据服务故障与恢复 | `Manual-Isolated` | 中间件启停故障演练 |
| Q07 | 配置缺失、非法配置与隔离恢复 | `Offline Unit` + `Manual-Isolated` | `ApolloConfigGuard` 启动拦截与 Apollo 热更专项 |
| Q08 | 上报、查询与告警时效 | `Manual-Isolated` | 真实负载性能与延迟专项 |
| Q09 | 多服务、多实例与高基数使用体验 | `Manual-Isolated` | 容量与高基数专项 |
| Q10 | 密码、令牌与通道凭据保护 | `Phase 1 · UI` + `Phase 2 · API` | `smoke.ui.spec.ts` 校验通道密钥不回显；令牌/口令保护补入 Phase 2 `07`/`08` |
| Q11 | 键盘、触屏与窄屏核心操作 | `Manual-Isolated` | 人工可访问性与移动端验收 |
| Q12 | 范围收敛与无数据新用户体验 | `Phase 1 · UI` + `Manual-Isolated` | `smoke.ui.spec.ts` 覆盖首屏渲染无错；空态完整走查归人工 |
