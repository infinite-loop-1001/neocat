# NeoCat 范围与追溯矩阵

> 上游依据：`docs/neocat-product-design-v2/`（CANONICAL，32 条端到端链路）

## 1. 技术决策

| 项 | 决策 |
|---|---|
| 后端运行时 | JDK 17 + Spring Boot 3.3 + Spring Modulith（单进程，10 个业务模块 + `common`） |
| 依赖管理 | `backend`、`client-java` 与可选 `client-java-spring` 各自独立 Maven 模块，无根 POM |
| 协议源 | 仓库根 `proto/neocat/ingest/v1/ingest.proto` 为唯一事实源；两端各自生成 Java 类 |
| ORM | MyBatis（仅用于 MySQL 配置与元数据） |
| 配置中心 | Apollo（技术运行参数）；平台业务配置存 MySQL |
| 配置库 | MySQL（账号/组织/大盘/告警规则/慢阈值/通道/服务实例目录/平台档案） |
| 报表与原始树库 | ClickHouse（分钟桶、小时桶、日/周/月汇总、原始 MessageTree、Trace 关系） |
| 上报协议 | HTTP + Protobuf（`client-java` 作为官方零框架依赖 SDK） |
| 外部通知 | 平台级配置，支持邮件（SMTP）、钉钉、飞书、Telegram 四个通道 |
| 测试 | Spock 离线单测，不连接 MySQL/ClickHouse/Apollo/外部通知服务 |
| 前端 | Vue 3 + TS + Vite + ECharts；单一 API 客户端 + `VITE_USE_MOCK` 开关 |

## 2. 技术指标目标值

| 指标 | 目标 |
|---|---|
| 上报接收 P99 | < 50ms，队列满立即返回（不阻塞业务） |
| 上报规模 | 几百服务、每天十亿级调用，单服务单日支持 ≤ 20 亿次 |
| 数据进入 | 秒级进入处理链路（队列消费延迟 P95 < 1s） |
| 报表可查延迟 | ≤ 1 分钟（当前小时内存聚合每分钟落库） |
| 查询接口 P95 | < 1s（小时范围、单服务） |
| 告警判定 | 每个完整分钟点判定一次，判定延迟 < 30s |
| 留存 | 分钟/小时汇总 ≥ 30 天；日/周/月 ≥ 13 个月；原始 MessageTree 7 天 |

## 3. 32 条业务流程链路 → 实现映射

域缩写：ID 身份会话、ORG 组织、CAT 服务目录、ING 上报、ANL 分析、TRC Trace、QRY 查询报表、DSH 大盘、ALT 告警、PLT 平台。

| # | 链路 | 域 | 后端模块 | 前端页面 | PRD 依据 |
|---:|---|---|---|---|---|
| 1 | 平台初始化 | PLT/ID | platform + identity | 首次启动引导 | 01 §2 |
| 2 | 创建账号 | ID | identity | 账号管理 | 01 §3.1 |
| 3 | 登录 | ID | identity | 登录 | 01 §4.1 |
| 4 | 重置密码 | ID | identity | 账号管理 | 01 §3.3 |
| 5 | 授予管理员 | ID | identity | 账号管理 | 01 §3.2 |
| 6 | 禁用/启用账号 | ID/ALT | identity + alert | 账号管理 | 01 §3.4 |
| 7 | 建组织树 | ORG | organization | 组织树 | 01 §5.1 |
| 8 | 管理成员 | ORG | organization | 组织树 | 01 §6 |
| 9 | 变更组织拓扑 | ORG | organization + dashboard | 组织树 | 01 §5.2 |
| 10 | 删除叶子 | ORG | organization（级联 dashboard） | 组织树 | 01 §5.3 |
| 11 | 本地上报 | ING/CAT | ingest + catalog | —（SDK） | 02 §2 |
| 12 | 上报校验 | ING | ingest | — | 02 §4 |
| 13 | 自动发现 | CAT | catalog | 服务列表 | 02 §5 |
| 14 | 上报幂等 | ING | ingest | — | 02 §6 |
| 15 | 过载丢弃 | ING | ingest | — | 02 §8 |
| 16 | 实时分析扇出 | ANL | analysis | — | 02 §9 |
| 17 | Transaction 诊断 | QRY/TRC | query + trace | 报表 Type→Name→趋势→取样→Trace | 03 §7 |
| 18 | Event 诊断 | QRY | query | 报表（Event） | 03 §8 |
| 19 | Problem 诊断 | QRY/ANL | analysis + query | Problem | 03 §9 |
| 20 | Host | QRY | query | Host（类型 HEARTBEAT） | 03 §10 |
| 21 | Metric 诊断 | QRY/ANL | analysis + query | Metric | 04 §1–4 |
| 22 | 依赖诊断 | QRY/ANL | analysis + query + trace | 依赖 | 04 §6–8 |
| 23 | 时间滚动与留存 | PLT | analysis（调度）+ platform + query | 时间范围控件 | 03 §2, 00 §10 |
| 24 | 创建大盘 | DSH | dashboard | 叶子大盘 | 05 §2–4 |
| 25 | 编辑卡片 | DSH | dashboard | 卡片编辑 | 05 §4–7 |
| 26 | 创建服务告警 | ALT | alert | 告警配置 | 06 §7 |
| 27 | 创建组织告警 | ALT/DSH | alert + dashboard | 告警配置 | 06 §8, 05 §8 |
| 28 | 预告警 | ALT | alert | 告警配置（试算） | 06 §4 |
| 29 | 启用告警 | ALT | alert | 告警列表 | 06 §3.2 |
| 30 | 运行告警 | ALT | alert + platform（分发） | — | 06 §5, §10 |
| 31 | 规则变更 | ALT/DSH | alert + dashboard | 卡片/告警编辑 | 06 §3.3, 05 §8 |
| 32 | 收件人变化 | ALT/ID/ORG | alert + identity + organization | 账号/组织管理 | 06 §9 |

覆盖检查：32/32，无 PRD 链路未被映射。

## 4. 明确不做（实现中必须不出现）

原版 CAT 客户端与协议兼容、SSO/LDAP/OAuth、用户自助注册、个人大盘、非叶子挂大盘、服务绑定组织、环境字段、非 JVM Heartbeat、按服务覆盖慢阈值、告警恢复通知/静默窗口/智能异常检测、告警确认与 P1/P2、告警事件历史页、邮件/钉钉/飞书/Telegram 以外的外部通知通道、运行期修改平台时区、产品内操作审计查询、全局大盘、应用总览、Business 漏斗、问题单工作流、CPU/Load Heartbeat。

## 5. 跨域口径清单（实现中不可走样的语义）

1. **固定时区**：初始化设定，所有自然周期、环比、告警分钟点共用；运行期只读。
2. **QPS**：范围内总次数 ÷ 报表实际覆盖秒数；当前小时分母为整点至当前时刻；多机器先合并分子再除公共分母。
3. **时间桶**：左闭右开 `[bucketStart, bucketEnd)`；首尾部分桶按实际覆盖计算并标注。
4. **趋势默认**：桶内 Hits 总次数，不是 count/min 也不是默认 QPS。
5. **缺数据 ≠ 0**：缺数显示缺口并打断告警滑动窗口；确认无调用才显示 0，且耗时/比例类显示无值。
6. **分位合并**：桶内合并原始分布重算，不平均子桶分位。
7. **Trace 过期**：>7 天禁用下钻，汇总仍可查。
8. **告警窗口**：X 为整条规则的滑动窗口长度；保存即关闭；编辑即关闭；启用后只从启用后完整分钟点建窗。
9. **告警无历史**：正式触发不落站内历史，发送失败仅写运行日志。
10. **自动发现**：合法身份通过即建服务/实例目录，即使随后队列满被丢。
11. **幂等**：`messageId` 全局唯一；同 ID 同内容幂等，同 ID 异内容拒绝。
12. **迟到**：仅接受当前自然小时与上一自然小时；更早整棵拒绝且不回补。
13. **Metric Top1000**：每小时独立排名，其余并入 `other`；跨小时缺口不显示 other 值。
14. **依赖缺失**：下游树缺失不影响依赖边统计，Trace 缺失节点与之分开表达。
15. **大盘公式**：单位内部校验，除零不可计算，任一输入缺数则结果为缺口。
16. **组织权限**：直系 + 祖先继承，即时生效，管理员无旁路。
