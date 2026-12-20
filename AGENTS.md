# AGENTS.md — NeoCat

NeoCat 由三部分组成：Spring Boot 3.3 + Spring Modulith 后端、Java SDK、Vue 3 / Vite 前端。
产品事实源（32 条端到端链路）在 `docs/neocat-product-design-v2/`；技术方案在
`docs/neocat-technical-design/`；现场操作手册在 `docs/development/`。

## 编码规范（必须遵守）

修改代码、测试或依赖前，必须阅读并遵守 [.agents/coding-standards/README.md](.agents/coding-standards/README.md)，
以及其中引用的 Java、HTTP API 和 MySQL 锁规范。强制项不得绕过；建议项的必要例外要说明理由并提供测试。
全仓重构保持现有 JSON / Protobuf 契约，Controller 使用专用 DTO、Convert 与 `ResponseEntity<T>`。
类型引用（含注解与测试）使用 import + 简单类名，仅同一源文件确有同名类型冲突时保留必要的全限定名。
未经用户明确要求，不执行 Git 暂存、提交、推送或调整已有暂存状态；用户自行 review 后操作 Git。

## 工具优先级：优先使用 IDE MCP

本仓库在 IntelliJ IDEA 中打开，并接入了 IDE MCP（`neocat-mcp`）。查找、阅读、改符号和验证时
**优先用它**，只有它做不到时再退回 shell / 通用文本工具。

| 任务 | 优先用 | 不要用 |
|---|---|---|
| 找类/方法/字段 | `search_symbol` | 猜路径、盲搜 |
| 谁调用它 / 它调用了谁 | `analyze_calls`（`INCOMING_CALLS` / `OUTGOING_CALLS`） | 文本搜索拼调用图 |
| 正则 / 文本 / 文件搜索 | `search_regex` / `search_text` / `search_file` | `grep` / `find` |
| 读文件（含 jar 内与反编译） | `read_file` | `cat` |
| 目录结构 | `list_directory_tree` | `ls` / `tree` |
| 符号声明与文档 | `get_symbol_info` | 猜签名 |
| 改符号名 | `rename_refactoring` | 全局文本替换 |
| 格式化 | `reformat_file` | 手工排版 |
| 编译校验 | `build_project` | 只看文本改动 |
| 静态问题 | `lint_files` / `get_file_problems` | 靠肉眼 |
| 跑命令 | `execute_terminal_command`（需用户确认） | 另开 shell |
| 运行时取值 | `xdebug_*` | 临时加 print |

- 编辑后用 `build_project` / `lint_files` 验证，再跑 Maven 或 npm 测试。IDE 解析基于真实类型，
  比文本匹配可靠；文本搜索结果不能当作类型绑定正确的证据。
- Groovy/Spock 规格是动态类型，方法改名不是编译错误，只在运行时失败：用 `rename_refactoring`
  连带更新引用，优于文本替换。
- IDE MCP 的数据库工具（`execute_sql_query`、`preview_table_data` 等）面向真实连接，属于现场操作：
  默认不使用，也不把它的结果当作离线测试证据。
- MCP 不可用时才退回 shell，并在结论里说明该证据来自文本而非 IDE 解析。

## 仓库结构（不明显的地方）

- **没有根 `pom.xml`，也没有 `mvnw`。** `backend/`、`client-java/` 与可选的 `client-java-spring/`
  是三个独立 Maven 模块，没有父 POM。用 `-f` 分别构建。
- `client-java` 是**零框架依赖**的核心 SDK（类路径上不能出现 `org/springframework`，有规格守着）；
  Spring MVC 的入口拦截器与自动装配放在 `client-java-spring`，它依赖 `client-java` 并在本地安装后构建。
- 文档里可能仍写着 `./mvnw -pl backend ...` —— 那是过期的，用下面的命令。
- **不是 Git 仓库。** 无法提交、diff 或推送。
- 后端模块位于 `backend/src/main/java/com/neocat/{identity,organization,platform,catalog,ingest,analysis,trace,query,dashboard,alert}`，另有 `common`、`protocol`。模块边界由代码强制，不只是约定（见下文）。
- `proto/neocat/ingest/v1/ingest.proto` 是上报协议的**唯一事实源**。`backend` 与 `client-java` 都从它生成 Java。禁止新增第二份 `.proto`。

## 构建与测试

在仓库根执行。离线（`-o`）是常规且受支持的。

```bash
mvn -f backend/pom.xml test
mvn -f client-java/pom.xml test
mvn -f client-java/pom.xml install -DskipTests   # client-java-spring 依赖它的本地安装
mvn -f client-java-spring/pom.xml test
mvn -f backend/pom.xml -DskipTests package
mvn -f client-java/pom.xml -DskipTests package

cd front && npm test && npm run flow && npm run build
```

运行单个后端规格（Surefire 只收 `*Spec`，排除 `*IT`）：

```bash
mvn -o -f backend/pom.xml test -Dtest=ModuleBoundarySpec -Dsurefire.failIfNoSpecifiedTests=false
```

### 跨端检查（改动 API、错误码或协议后执行）

```bash
node scripts/check-contract-alignment.mjs   # 前端端点 vs 后端控制器
node scripts/check-error-codes.mjs          # ErrorCode.java vs front/src/api/error-codes.ts
node scripts/check-coding-standards.mjs     # 禁用项、重复 key、成员间距与编译参数
node --test scripts/check-coding-standards.test.mjs  # 检查器自身规格（需要 JDK）
node scripts/check-protocol-drift.mjs       # 需先打包两端
```

`check-protocol-drift.mjs` 读取生成源码，所以要先跑上面两条 `package`。
Protobuf 字段号不一致**不会报错**，而是静默解析错位导致数据错乱 —— 这就是该检查存在的理由。

## Testing Rules
- 业务服务运行在宿主机（通过 IDEA MCP 启动/重启），沙箱内禁止直接执行 `java`、`mvn` 或在前端主目录执行 `npm install`。
- 自动化浏览器测试在当前沙箱内使用无头 Chromium（Playwright）执行，目标地址统一使用 `http://host.docker.internal:<宿主机端口>`。
- 如需安装测试脚本依赖，仅允许在独立的 `e2e/` 目录中操作。

## 测试硬约束（见 `07-config-and-testing.md` §2）

- 测试必须在**无中间件、无网络**下全绿：禁止连接 MySQL、ClickHouse、Apollo、Redis、SMTP、钉钉、飞书、Telegram。
- 禁止用 H2 或 Testcontainers 冒充真实中间件。
- Mapper/DAO 连通性留待人工（`*IT`，被 Surefire 排除）。目前没有任何 `@Tag("integration")` 测试。
- 后端当前时间统一经公共静态 `TimeProvider` 获取，不通过 Spring 注入 Clock，TimeProvider 也不提供设置时钟的方法；Groovy 单测直接给其私有静态时钟字段赋值，结束后赋回 `Clock.systemUTC()`，不使用线程隔离或恢复作用域，领域代码禁止 `Instant.now()`。
- 动态 Apollo 配置用 `public static volatile` 字段；`SpockConfig.groovy` 关闭并行执行，
  因为测试会通过 `StaticConfigFixture` 修改共享静态状态。
- 外部通知已支持邮件（SMTP）、钉钉、飞书、Telegram 四个平台级通道（位于 `platform/infra/channel/` 与 `AlertNotificationEventHandler`）；单测必须通过注入替身隔离网络，禁止在测试中真实外发。

## 容易踩的坑

- **Apollo 是启动必需项。** `ApolloConfigGuard` 在缺任一必需键时启动失败。
  必需键 = `FRAMEWORK_KEYS` 加上 `ApolloConfigGuard.DYNAMIC_CONFIG_TYPES` 中 8 个类的每个
  `@ApolloStaticValue` 字段。**新增配置类必须登记进去**，否则不受校验。
- **Apollo 启动配置与 Meta 地址分开管理。** `backend/src/main/resources/bootstrap.properties`
  固定 `app.id=neocat`、`apollo.bootstrap.enabled=true`、`apollo.bootstrap.namespaces=application`
  （多个 namespace 用逗号分隔），由 `application.properties` 通过 `spring.config.import` 显式导入。
  Meta 地址不写入源码：启动时通过 JVM 参数 `-Dapollo.meta=http://<apollo-meta-host>:8080`
  或环境变量 `APOLLO_META` 提供。IDEA 中填入 **VM options**，不是 Program arguments；
  命令行示例：`java -Dapollo.meta=http://<apollo-meta-host>:8080 -jar backend/target/neocat-backend-0.1.0-SNAPSHOT.jar`
  （需先按下文显式 repackage）。`-Dapollo.meta` 必须放在 `-jar` 之前。
- **Apollo 环境在后端启动时指定，不随业务 HTTP 请求切换。** IDEA 的 **VM options** 示例：
  `-Denv=DEV -Dapollo.meta=http://<dev-meta-host>:8080`；对应 Portal 的 `dev` 环境、
  AppId `neocat`、默认 cluster `default`、namespace `application`。命令行示例：
  `java -Denv=DEV -Dapollo.meta=http://<dev-meta-host>:8080 -jar backend/target/neocat-backend-0.1.0-SNAPSHOT.jar`。
  当前 Apollo Client 2.4.0 在显式指定 `apollo.meta` 时直接使用该地址，不按 `env` 自动切换 Meta；
  实际配置来自该服务连接的 ConfigDB。切换生产环境须同时指定 `-Denv=PRO` 和生产 Meta 地址，
  只改 `env` 或在 Portal 增加环境名称并不会创建独立环境。`spring.profiles.active=dev` 是
  Spring Profile，不等于 Apollo 的 `env=DEV`；业务请求无需添加 `env` 查询参数或请求头。
  如果本地开发能访问 Meta，但 `/services/config` 返回的 `homepageUrl` 是不可达的容器地址，
  应修正 ConfigService 注册地址；临时可用
  `-Denv=DEV -Dapollo.config-service=http://<dev-configservice-host>:8080` 直接指定 ConfigService，
  绕过 Meta 发现（不再从 Meta 刷新服务列表）。此方式同样由目标服务决定配置环境，不能靠 `env` 自动切换。
- **领域对象使用普通类 + Lombok（禁止 `record`）。** 字段 `x` 暴露 `getX()`（`boolean` → `isX()`）。
  手写的行为方法保留原名（例如 `ParseOutcome.valid()`、`TraceTreeNode.messageId()`）。
- **`-parameters` 编译参数是关键依赖。** 普通类的 `@RequestBody` 绑定靠它；删掉会让 JSON 字段
  静默变成 `null`，而 Groovy mock 单测**测不出**。两个 POM 里都不要移除。
- **前端 `/api` 代理已补齐（`front/vite.config.ts`）。** `server.proxy['/api']` 指向
  `http://127.0.0.1:8080`，`changeOrigin: true`；`VITE_USE_MOCK=false npm run dev` 可直接同源联调
  （浏览器只见 5173，登录 Cookie 同源回传）。后端地址不同机时改 target 或用同源反向代理。
  前端默认走 mock（`VITE_USE_MOCK !== "false"`）；关闭方式：`front/.env.local` 写
  `VITE_USE_MOCK=false`（已 gitignore），或命令行 `VITE_USE_MOCK=false npm run dev`。
  注意 `src/config.ts` 里必须保持字面量 `import.meta.env`，先赋给中间变量会让 Vite 的静态替换失效。
- **普通 `package` 产物不可直接运行。** 可执行 jar 要显式 repackage：
  `mvn -f backend/pom.xml -DskipTests package org.springframework.boot:spring-boot-maven-plugin:3.3.13:repackage`。
- **模块边界由测试强制。** `ModuleBoundarySpec` 校验 `allowedDependencies`、循环依赖、具名接口，
  以及 `named-interface-types.properties` 基线。改包名/`@NamedInterface` 可能让它失败。
- Groovy/Spock 规格是动态类型 —— 方法改名不是编译错误，只在运行时失败。
  优先用编译器驱动修正，而不是盲目文本替换。

## 文档地图

- `docs/neocat-product-design-v2/` — 产品行为事实源（32 条链路）。分域文档不得重新定义共享术语。
- `docs/neocat-technical-design/` — 架构、模块、接口契约、建表脚本（`05-mysql-schema.sql`、`06-clickhouse-schema.sql`）、配置与测试。
- `docs/development/integration-test-runbook.md` — T00、T01–T32（每条链路一个）与 T33–T39 现场用例；当前全部为 `NOT_RUN`。
- `docs/development/middleware-docker-deployment.md` — 异机逐容器中间件部署。
- `docs/development/mysql-lock-verification.md` — MySQL 锁表与真实双连接锁验收，当前 NOT_RUN。

## 状态诚实原则

离线单测与前端 mock 动线通过，但**真实 MySQL / ClickHouse / Apollo / Spring 装配 / 外部投递
从未在真实端口上跑过**。不要把系统描述为生产就绪，也不要暗示中间件已验证。
