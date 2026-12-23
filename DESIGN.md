# NeoCat Design System Specification (DESIGN.md)

> **Version**: 2.0 (Architectural Telemetry · 瑞士极简工业升级版)
> **Scope**: NeoCat Web Frontend (`front/`, Vue 3 + Vite + ECharts)
> **Visual Ethos**: 灰白克制、精密网格、零装饰阴影、色彩完全让位给数据曲线与异常状态。

---

## 1. 设计理念与视觉北极星 (Design Philosophy)

NeoCat 是一款高密度应用性能监控（APM）平台，服务于研发与 SRE 在排障、容量评估和实时巡检场景下的快速扫读。视觉系统遵循 **Architectural Telemetry（建筑级精密遥测）** 理念——延续原版瑞士国际主义网格与极简工业基因，在排版层级、灰阶表面层次、图表可读性与交互反馈上全面精修：

1. **灰白克制（Chromatic Restraint）**：
   - 导航栏、侧边栏、按钮、表单、表格容器、模态框等**所有界面骨架均采用无彩色（Achromatic）灰白与碳黑体系**。
   - **彻底移除装饰性品牌蓝**：主操作按钮、选中态指示条、时间刻度激活态与焦点环均使用深碳墨（`#111317`）与中性石板灰，避免界面自身与折线图、告警状态争抢视觉注意力。
   - **色彩必须由遥测数据赢得（Color Is Earned by Telemetry）**：高饱和色彩仅用于两类元素——① ECharts 数据曲线与实例图例；② 异常、失败、缺失、超期、告警触发与健康验证等语义状态。
2. **数据诚实（Data Honesty）**：
   - 缺数不等于零（`null` 必须断线，绝不补 0）；部分覆盖（`PARTIAL`）与实时桶（`REALTIME`）在图例/提示中保持清晰区分。
   - Problem 取样条带（`l / o / g`）严格只表达时间先后档位，**禁止按状态着色**，以明度阶梯体现新旧顺序。
   - 零值与空位（`0`、`0.00%`、`—`）在表格中降噪为浅灰，让真正大于 0 的失败数、异常率与长尾耗时自然浮现。
3. **精密结构线与零阴影（Hairline Architecture, Zero Shadows）**：
   - 全面禁用弥散投影（`box-shadow` 仅允许用于无模糊的硬质内描边 `inset 2px/3px 0 0`）。
   - 层次由「表面明度阶梯 + 三层结构线」共同构建；容器圆角保持 `0px`，微交互控件（按钮、输入框、标签）限制在 `2px`，坚决杜绝胶囊圆角与卡片浮雕。
4. **最短动线（Shortest Path to Diagnosis）**：
   - 保持全站信息架构与 PRD 32 条链路一致：不新增总览大屏、Business 漏斗或跨服务 Hosts 总览；服务报表域（Transaction / Event / Problem / Host / Metric / Dependency）铺满工作区全宽，管理与配置类页面维持 `1280px` 最佳阅读宽度。JVM 实例页对外叫 Host，路径 `/host`，报表类型仍是 `HEARTBEAT`。

---

## 2. 色彩与表面系统 (Color & Surface Tokens)

### 2.1 无彩色骨架与表面阶梯 (Neutral Surfaces & Ink)

表面层级按「画布最轻 → 工作纸面最净 → 嵌套结构次轻 → 碳墨主控最重」排列：

| Token | Hex | 用途说明 |
|---|---|---|
| `--bg-canvas` | `#F5F6F8` | 登录/初始化背景底板、侧边栏底层背景 |
| `--bg-paper` | `#FFFFFF` | 主工作区底色、图表画布、表格主体、模态框与输入域底色 |
| `--bg-subtle` | `#F7F8FA` | 表头底色、Problem 分类栏、规范提示条、图表标题栏、悬停行底色 |
| `--bg-muted` | `#ECEEF2` | 禁用输入框底色、选中芯片底色、次级按钮悬停底色 |
| `--bg-active-tint` | `#F0F2F5` | 表格聚焦行（配合左侧 `3px` 碳黑硬边）、侧边栏激活项 |
| `--ink-primary` | `#111317` | 主标题、核心指标数值、主按钮填充、激活导航指示条、焦点框 |
| `--ink-secondary` | `#3C424D` | 正文文本、非激活导航、次级按钮文字 |
| `--ink-muted` | `#666E7A` | 提示文案、图表副标题、单位标注、弱化说明 |
| `--ink-subtle` | `#9198A3` | 表头微标签、零值（`0` / `0.00%` / `—`）、占位符、最旧取样档位 `g` |
| `--ink-inverse` | `#FFFFFF` | 深碳黑按钮/选中态上的反白文字 |

### 2.2 三层结构边框体系 (Three-Tier Hairline Borders)

越靠近骨架结构越硬，越靠近高频数据行越轻：

| 层级 | Token | Hex | 线宽 | 使用场景 |
|---|---|---|---|---|
| **结构线（Structural）** | `--border-strong` | `#181A1F` | `1px` / `2px` | 面板标题下沿（`2px`）、主按钮外框、表头底线、模态框外框、Problem 分组分隔线 |
| **控件线（Control）** | `--border-control` | `#C8CDD5` | `1px` | 输入框、下拉框、时间范围导航框、筛选栏容器、图表外框、次级按钮、状态标签 |
| **扫描线（Hairline）** | `--border-soft` | `#E6E8EC` | `1px` | 数据表格行分隔线、组织树连接线、Trace 子节点缩进引导线、面板内部分区线 |

### 2.3 交互主控色 (Primary Interactive Accent — Achromatic Ink)

| Token | Hex | 用途说明 |
|---|---|---|
| `--accent` | `#111317` | 主按钮背景、时间刻度选中态、导航激活底边/左边条、复选框 `accent-color`、焦点轮廓 |
| `--accent-hover` | `#272B33` | 主按钮悬停背景 |
| `--accent-on` | `#FFFFFF` | 主控色上的前景色 |
| `--link` | `#181A1F` | 文本链接（配合 `1px` 虚线或底划线 `text-decoration-color: #9198A3`，悬停转为实线 `#111317`） |

### 2.4 语义状态色 (Semantic Status Tokens — Strictly for Telemetry & Alerts)

仅在表达异常、风险、缺口、告警、启用/停用等明确状态时使用；大面积背景洗色极度克制（≤ 6% 饱和度）：

| 语义 | 前景 / 描边 Token | Hex | 极浅底色 Token | 底色 Hex | 描边浅色 | 适用场景 |
|---|---|---|---|---|---|---|
| **危险 / 异常 / 缺失** | `--danger` | `#C92A2A` | `--danger-bg` | `#FFF5F5` | `#F3C4C4` | 失败数 > 0、失败率 > 0、Problem `exception` 条、Trace `MISSING` 节点、预告警 `TRIGGER`、禁用账号、表单报错、删除确认 |
| **警告 / 慢查询 / 超期** | `--warn` | `#9A6700` | `--warn-bg` | `#FEFCE8` | `#E8D48B` | Problem 慢类（`long-*`）指示条、Trace `EXPIRED` 节点、原始树已过期、预告警 `INSUFFICIENT_DATA` |
| **正常 / 健康 / 启用** | `--success` | `#157F47` | `--success-bg` | `#F0FDF4` | `#B8E3C9` | Trace `PRESENT` 节点、告警规则「已启用」、预告警「不触发/满足」、账号「启用」、叶子组织标记 |
| **中立 / 关闭 / 未触发** | `--neutral` | `#525866` | `--neutral-bg` | `#F3F4F6` | `#D4D8DF` | 告警规则「已关闭」、普通用户、非叶子组织、计数标签 |

### 2.5 数据可视化序列色板 (Data Visualization Palette — ECharts)

在完全无彩色的灰白界面中，8 个高色相分离度的工程序列色拥有极高辨识度；实例按固定顺序取色，保证跨小图颜色记忆一致：

| 序号 | Token | Hex | 色相名称 | 典型映射 |
|---|---|---|---|---|
| 1 | `--series-1` | `#2563EB` | Precision Cobalt | 主序列 / 当前周期曲线 / 实例 #1 |
| 2 | `--series-2` | `#DC2626` | Signal Vermilion | 异常/高对比实例 #2 / 阈值警示线 |
| 3 | `--series-3` | `#0D9488` | Telemetry Teal | 实例 #3 / 日环比基准（虚线） |
| 4 | `--series-4` | `#D97706` | Instrumentation Amber | 实例 #4 / 周环比基准（虚线） |
| 5 | `--series-5` | `#7C3AED` | Spectral Violet | 实例 #5 / 月环比基准（虚线） |
| 6 | `--series-6` | `#059669` | Emerald Pulse | 实例 #6 |
| 7 | `--series-7` | `#DB2777` | Magenta Signal | 实例 #7 |
| 8 | `--series-8` | `#475569` | Blueprint Slate | 实例 #8 / 辅助参考线 |

---

## 3. 字体与数字排版系统 (Typography & Tabular Numerals)

### 3.1 字体族 (Font Stacks)

```css
--font-sans: "IBM Plex Sans", "PingFang SC", "Noto Sans SC", "Hiragino Sans GB", "Helvetica Neue", Arial, sans-serif;
--font-mono: "IBM Plex Mono", "JetBrains Mono", "SF Mono", Menlo, Consolas, monospace;
```

- **中英混排原则**：界面中文与英文标题使用 `--font-sans`；所有技术标识符（服务名、端点名、JVM 指标名 `jvm.memory.heap.used`、异常类名、IP、MessageId、公式 `failures / hits`、时间范围与统计数值）强制使用 `--font-mono`。
- **等宽对齐数字**：所有 `.num` 与表格数值单元格强制声明 `font-family: var(--font-mono); font-variant-numeric: tabular-nums; text-align: right;`。

### 3.2 字号与层级标尺 (Type Scale)

| 角色 | Token | 大小 / 行高 | 字重 | 字体族 | 特殊样式 |
|---|---|---|---|---|---|
| 独立页标题（登录/初始化） | `--text-2xl` | `22px / 28px` | `600` | Sans | `letter-spacing: -0.02em` |
| 面板主标题 (`h2`) | `--text-xl` | `18px / 24px` | `600` | Sans | `letter-spacing: -0.015em` |
| 分组标题 (`h3`) | `--text-lg` | `15px / 20px` | `600` | Sans | `letter-spacing: -0.01em` |
| 子分区标题 (`h4`) | `--text-base` | `14px / 20px` | `600` | Sans | `color: var(--ink-secondary)` |
| 标准正文 / 表单 | `--text-sm` | `13px / 20px` | `400` | Sans | 控件、正文、下拉选项 |
| 表格正文 / 紧凑文本 | `--text-sm` | `13px / 18px` | `400/500` | Sans / Mono | 关键标识符加粗至 `600` |
| 辅助提示 / 图例 / 元数据 | `--text-xs` | `12px / 18px` | `400` | Sans / Mono | `color: var(--ink-muted)` |
| 架构微标签（表头 / 侧栏标题 / 字段名） | `--text-2xs` | `11px / 14px` | `600` | Sans | `text-transform: uppercase; letter-spacing: 0.06em; color: var(--ink-subtle)` |

---

## 4. 空间网格、布局骨架与响应式 (Layout & Spatial System)

### 4.1 间距基准 (4px Base Grid)

`--space-1: 4px` · `--space-2: 8px` · `--space-3: 12px` · `--space-4: 16px` · `--space-5: 20px` · `--space-6: 24px` · `--space-8: 32px`。

### 4.2 应用壳层骨架 (`ShellView`)

```text
┌──────────────────────────────────────────────────────────────────────────────┐
│ [■■ NeoCat] │ 服务报表  组织大盘  告警 │ 服务: order  TZ Asia/Shanghai │ ⚙ root ⎋ │  48px Masthead
├─────────────┴──────────────────────────┴───────────────────────────────┴─────┤
│ MONITOR DOMAIN          │  <main class="workspace">                          │
│ ▌Transaction            │  padding: 24px (--space-6)                         │
│   Event                 │                                                    │
│   Problem               │  ┌──────────────────────────────────────────────┐  │
│   Host                  │  │ Panel Header (2px #181A1F bottom rule)       │  │
│   Metric                │  ├──────────────────────────────────────────────┤  │
│   Dependency            │  │ Spec Hint Strip (subtle 2px left rule)       │  │
│                         │  ├──────────────────────────────────────────────┤  │
│ SERVICES           [2]  │  │ Data Surface / Charts / Matrix / Tables      │  │
│ [🔍 搜索服务         ]   │  │                                              │  │
│ ▌order               2  │  └──────────────────────────────────────────────┘  │
│   pay                1  │                                                    │
│ 232px Side Rail         │  1fr Fluid Workspace                               │
└─────────────────────────┴────────────────────────────────────────────────────┘
```

- **顶栏（Masthead, `48px`）**：
  - 底色 `#FFFFFF`，底边 `1px solid #C8CDD5`。
  - 品牌区：2×2 碳黑方阵徽标（`#111317`，4 个 `5px × 5px` 精密方块，`2px` 间距）+ `NeoCat` SemiBold 字标。
  - 一级导航：`服务报表`、`组织大盘`、`告警`，高度撑满 `48px`，激活态使用底部 `2px solid #111317` 实线与 `#111317` 文字。
  - 上下文信息区：以极细垂直分隔线（`1px × 14px`, `#E6E8EC`）区隔「当前服务 `order`」与「时区 `TZ Asia/Shanghai`（Mono 徽章）」。
  - 右侧工具区：采用统一 `16px`、`1.5px` 描边 SVG 线性图标替代原始 Unicode 字符（管理齿轮弹层、账号名称 Mono 标签、退出图标）。
- **左侧导航轨（Side Rail, `232px`）**：
  - 底色 `#F5F6F8`，右边界 `1px solid #D4D8DF`。
  - 上半区 `MONITOR DOMAIN`：严格列出 6 个服务报表域（`Transaction` / `Event` / `Problem` / `Host` / `Metric` / `Dependency`，首字母大写）。激活项铺纯白底 `#FFFFFF` + 左侧 `2px solid #111317` 硬边 + 字重 `600`。Host 对应 JVM 实例页，路径 `/host`。
  - 下半区 `SERVICES`：内嵌紧凑搜索框（带 14px 搜索图标）+ 服务列表，每行右侧以等宽浅灰徽标展示实例数。
- **工作区宽度契约（严格匹配现有单测保护）**：
  - 通用页面（服务列表、大盘、告警、Trace、账号、组织、平台配置）：`.workspace-panel` 维持 `max-width: 1280px`。
  - 服务报表全宽页面（`ReportView`、`NameMetricsView`、`SeriesView`、`HeartbeatView`、`DependencyView` 使用 `.service-report-panel`；`MetricView` 使用 `.metric-panel`；`ProblemView` 使用 `.problem-panel`）：强制 `width: 100%; max-width: none; min-width: 0;`。
  - 趋势页双栏（`.series-layout`）：桌面端 `grid-template-columns: minmax(0, 1fr) 240px`，右侧筛选栏 `position: sticky; top: 0;`。

### 4.3 响应式断点 (Breakpoints)

- `≤ 960px`：趋势页 `.series-layout` 与依赖页 `.problem-split` 退回单列，筛选栏置于主内容下方或上方折叠。
- `≤ 744px`：应用壳层 `.page` 退回单列，侧边栏变为顶部横向导航块；顶栏隐藏 `.app-context`；Problem 矩阵退回单列分组堆叠；表单工具条纵向对齐。

---

## 5. 圆角、阴影与微交互规范 (Geometry, Borders & Motion)

| 属性 | 规范值 | 说明 |
|---|---|---|
| 容器圆角 `--radius-container` | `0px` | 面板、表格、图表框、侧栏、模态框、Problem 矩阵 |
| 控件圆角 `--radius-control` | `2px` | 按钮、输入框、下拉框、时间步进条、状态徽标 |
| 微点圆角 | `50%` | 仅用于 `6px` 状态点、图例色点及 `18px` `?` 口径按钮 |
| 投影（Shadows） | `none` | 全站零弥散投影；弹层与模态框使用 `1px solid #181A1F` 强轮廓 + 遮罩 `rgb(17 19 23 / 36%)` 确立层级 |
| 动效时长 | `120ms ease-out` | 仅用于背景色、边框色、文字色过渡；禁止弹跳、缩放位移等花哨动画 |
| 焦点态（Focus Ring） | `outline: 2px solid #111317; outline-offset: -2px` | 键盘 Tab 导航清晰可见，符合无障碍标准 |

---

## 6. 核心组件设计规范 (Component Specifications)

### 6.1 按钮体系 (Buttons)

统一高度 `32px`（紧凑工具条内 `28px`），圆角 `2px`，文字 `13px` 字重 `500`：

| 变体 | 背景 | 边框 | 文字 | 悬停态 |
|---|---|---|---|---|
| **Primary (`.btn-primary`)** | `#111317` | `1px solid #111317` | `#FFFFFF` | `#272B33` |
| **Secondary (`.btn`)** | `#FFFFFF` | `1px solid #181A1F` | `#111317` | `#F7F8FA` + `inset 2px 0 0 #111317` |
| **Ghost (`.btn-ghost`)** | `transparent` | `1px solid #C8CDD5` | `#3C424D` | `#F7F8FA` + 边框 `#181A1F` + 文字 `#111317` |
| **Danger (`.btn-danger`)** | `#FFFFFF` | `1px solid #C92A2A` | `#C92A2A` | `#FFF5F5` + `inset 2px 0 0 #C92A2A` |
| **Disabled** | `#F5F6F8` | `1px solid #E6E8EC` | `#9198A3` | `cursor: not-allowed` |

### 6.2 表单与密码域 (`PasswordField`)

- 输入框与下拉框：高度 `32px`，`padding: 0 10px`，底色 `#FFFFFF`，边框 `1px solid #C8CDD5`，悬停边框加深至 `#8C94A0`，聚焦为 `2px solid #111317` 内轮廓。
- 只读字段（如平台时区）：底色 `#F5F6F8`，文字 `#666E7A`，等宽字体。
- `PasswordField`：输入框与 `34px` 宽明文切换按钮无缝拼接（共用水平基准线，右按钮去左边框），图标采用 `16px` 线性眼型 SVG。

### 6.3 时间范围仪表控件 (`TimeScope`)

将原有零散边框统一为紧凑的 **30px 仪器条**：

```text
[ ◀ │ 14:00 – 15:00 │ ▶ ]  [ H │ W │ M ]  [ 回到现在 ]   [ 当前小时 ▾ ]  60s/点
```

- **窗口翻页器**：`1px solid #C8CDD5` 外框，左右箭头按钮宽 `28px`，中间时间戳采用 `--font-mono` 居中对齐，不可前进至未来时右箭头降不透明度至 `0.3`。
- **刻度切换组（`h / w / m`）**：相连分段按钮，激活态填充 `#111317` 碳黑 + 反白粗体等宽字符。
- **快捷下拉与粒度标签**：下拉菜单右侧附 `60s/点` 等宽浅灰只读标注，清晰传达聚合桶长。

### 6.4 规范提示条 (Specification Hint Strip)

取代当前裸露漂浮的 `.hint` 段落：
- 样式：底色 `#F7F8FA`，左侧 `2px solid #9198A3`，`padding: 8px 12px`，`12px` 中性灰字（`#525866`），重点规则词加粗为 `#111317`。让产品硬规则（如「缺数不等于零」「Event 无耗时分位」「规则保存后默认关闭」）成为冷静、有秩序的工程脚注。

### 6.5 高密度数据表格 (`.data-table`)

- 表头：底色 `#F7F8FA`，底部 `1.5px solid #181A1F`，字号 `11px` 大写追踪，数值列右对齐。
- 行高：`36px`（紧凑表 `.compact` 为 `30px`），行间 `1px solid #E6E8EC`。
- **异常值自动浮现规则**：
  - `Fail = 0` 或 `Failure Rate = 0.00%`：文字色 `#9198A3`（视觉退后）。
  - `Fail > 0` 或 `Failure Rate > 0`：文字色 `#C92A2A` + `font-weight: 600`（视觉立刻聚焦）。
  - 可钻取行（`.clickable-row`）：悬停底色 `#F7F8FA` + 左侧 `inset 2px 0 0 #111317`，末列隐现 `→` 提示可下钻。
  - 聚焦行（`.is-focused`）：底色 `#F0F2F5` + 左侧 `inset 3px 0 0 #111317`。

### 6.6 状态徽标 (`.status`)

矩形微圆角（`2px`）、等宽 `11px`、`padding: 2px 7px`、`1px` 细边框 + 极浅语义底色，左侧可选配 `5px` 实心圆点强化扫读：
- `.status.success`：`#157F47` 字 / `#F0FDF4` 底 / `#B8E3C9` 框
- `.status.warn`：`#9A6700` 字 / `#FEFCE8` 底 / `#E8D48B` 框
- `.status.danger`：`#C92A2A` 字 / `#FFF5F5` 底 / `#F3C4C4` 框
- 默认中性 `.status`：`#525866` 字 / `#F5F6F8` 底 / `#D4D8DF` 框

### 6.7 图表规范 (`ReportChart` & `MiniChart` — ECharts Theme)

- **外框结构**：`#FFFFFF` 纸面底 + `1px solid #C8CDD5` 外框；顶部 `32px` 标题栏（`#F7F8FA` 底 + `1px solid #E6E8EC` 底线），左侧为等宽指标名与 `?` 口径触发器，右侧为等宽单位徽标（`bytes` / `ms` / `count`）。
- **网格与坐标轴**：
  - 仅保留水平虚线网格（`#ECEEF2`, `type: 'dashed'`），取消垂直网格线。
  - X 轴线 `1px solid #C8CDD5`，Y 轴隐藏轴线；刻度标签 `10–11px` `--font-mono` `#666E7A`。
- **折线与缺口语义**：
  - 主曲线 `width: 2`, `symbol: 'circle'`, `symbolSize: 4`, `connectNulls: false`（`null` 必须断线）。
  - 环比基准曲线（`DAY / WEEK / MONTH`）使用 `width: 1.5`, `type: 'dashed'`，与实线主曲线清晰分层。
  - 阈值对照线（大盘卡片 `markLine`）：`1px dashed #C92A2A`，标注阈值数值与方向。
- **提示框（Tooltip）**：
  - `backgroundColor: '#FFFFFF'`, `borderColor: '#181A1F'`, `borderWidth: 1`, `borderRadius: 2`, `extraCssText: 'box-shadow: none;'`，内容使用 `--font-mono`，首行为 ISO 桶起始时间，缺口明确显示 `缺口`。
- **小图图例（`MiniChart`）**：位于横轴下方，单列垂直可滚动（`max-height: 112px`），每行 `8px` 色点 + 等宽实例 IP，点击切换显隐（隐藏态文字淡化并加删除线）。

### 6.8 实例选择器 (`MachinePicker`)

- 紧凑结构盒：`1px solid #C8CDD5` 外框，`#FFFFFF` 底色；顶部工具栏包含搜索输入框、`已选 N 台` 等宽计数徽标、`返回全部机器聚合` 幽灵按钮。
- 实例勾选区：多列自适应等宽网格，勾选态整格切换为 `#F5F6F8` 微底色 + 碳黑复选框，不展示无意义的 Heartbeat 聚合和值。

### 6.9 Problem 分类矩阵与 `l / o / g` 取样条带

- **矩阵结构**：左侧 `168px` 固定分类轨（`#F7F8FA` 底）+ 右侧固定列宽数据表（保证 5 个分类组的 `Name / Total / P99 / Samples` 严格垂直对齐）。
- **语义左条**：分类块左侧 `3px` 状态指示条——`exception` 有命中时为 `#C92A2A`，`long-url / long-sql / long-call / long-cache` 有命中时为 `#9A6700`，0 命中时为 `#D4D8DF`。
- **`l / o / g` 条带精修**：
  - 保持「每取样 1 字符、左新右旧、三段纯时间档位、不携带状态色」的 PRD 硬约束。
  - 字符格尺寸优化为 `13px × 20px` 紧凑排列，以**无彩色明度阶梯**建立时间纵深：`l`（最新段 `#111317`）、`o`（中段 `#525866`）、`g`（最旧段 `#9198A3`）；悬停任意单格时反色为 `#111317` 碳黑块 + 纯白字符并弹出时间/耗时/状态 `title`。

### 6.10 分布式调用链树与耗时关系 (`TraceView` + `TraceTreeNode`)

Trace 页面的核心任务是在 3 秒内看清**两层嵌套结构**（服务内本地 Span 父子调用树 + 跨服务上下游 RPC 链路）、**耗时占比与包含关系**，并让**「耗时长且异常」的根因节点**在灰白骨架中一击即中：

1. **顶部链路摘要条 (Trace Summary Bar)**：
   - 位于面板标题与规范提示条之间，单行等宽指标条（`#F7F8FA` 底，`1px solid #C8CDD5` 框）：`总耗时 642 ms` · `服务节点 4` · `Span 8` · `缺失/超期 2` · 若存在「慢 + 异常」节点，最右侧显示高对比实心红标 **`关键瓶颈：pay-service.charge · 590 ms (91.9%)`**。
2. **显式双层树形连线（Orthogonal Hierarchy Connectors）**：
   - **服务内 Span 层级（Local Tree）**：每一层级缩进 `20px`，使用清晰的 `1px solid #B8BFC9` 正交垂直主干线 + 水平支线（`├─` / `└─`）连接父子 Span，节点前附微型结构符（实心方块 `▪` = Transaction、空心圆 `○` = Event、外呼箭头 `↗` = Remote Call），父节点带 `[−]` 折叠控件，彻底消除平铺感。
   - **跨服务上下游层级（Service Hop Tree）**：下游服务卡片缩进嵌套于父服务容器下方，通过左侧 `2px solid #181A1F` 硬质折线连接器 + 等宽跳数标签（`L0 order` → `L1 pay` / `L1 stock` / `L1 inventory` + `RPC ↘` 标识）明确标注父子服务归属关系。
3. **统一刻度耗时关系条 (Unified Duration & Share Column)**：
   - 以根节点总耗时为 `100%` 基准，表头展示统一相对刻度尺（`0% · 25% · 50% · 75% · 100%` / 对应毫秒刻度）。
   - 每行耗时区并排展示「相对时长条 + 精确毫秒 + 占根耗时百分比（如 `590 ms · 91.9%`）」；父 Span 展示总耗时外框与子调用汇总占比，子 Span 按调用顺序依次推进呈现包含与递进关系（`EVENT` 类型无耗时，以竖线刻度点 `◆` 标示触发位置，耗时列显示 `—`）。
4. **三级异常与「慢 && 异常」着重标红规范**：
   - **正常 Span**：中性灰白行底，浅灰时长条（`#C8CDD5`），等宽黑字耗时，弱灰占比。
   - **仅耗时长（慢、未报错）**：超过平台慢阈值（`slow.url / sql / call / cache`）或占总耗时 ≥ 40% 且 `status === "0"` 时，使用克制琥珀警告（`#9A6700` 耗时文字、`#D97706` 时长条、`慢` 浅黄标签），不与致命故障混淆。
   - **仅异常（未超时）**：标准红框 `失败` 标签 + `#C92A2A` 异常详情。
   - **耗时长 && 异常（Critical Bottleneck — 着重标红）**：同时满足慢阈值（或高耗时占比）且 `status !== "0"` 时触发全行最高优先级警示——
     - 整行极浅红洗底（`#FFF1F1`）+ 行首 `3px solid #C92A2A` 强红边；
     - Span 名称、耗时数字与占比全部加粗为深红 `#C92A2A`；
     - 时长条切换为高饱和警示红 `#DC2626`；
     - 状态列展示**实心红底白字高对比标签 `慢 · 异常`**（`#C92A2A` 底 / `#FFFFFF` 字），详情列以等宽红字展示完整错误原因。

---

## 7. 全站 20 个页面改版蓝图 (Page-by-Page Redesign Blueprint)

| 分组 | 页面（View） | 路由 | 核心布局与改版要点 |
|---|---|---|---|
| **入口与安全** | `LoginView` | `/login` | `#F5F6F8` 极简工业画布 + 居中 `400px` 纸白卡片（`1px solid #181A1F` + 顶部 `3px` 碳黑冠线），2×2 黑白徽标、清晰表单间距、全宽碳黑提交按钮。 |
| | `InitializeView` | `/initialize` | 复用认证卡片骨架（宽 `440px`），时区下拉下方配规范脚注条强调「初始化后不可修改」，双密码域配线性显隐按钮。 |
| | `ChangePasswordView` | `/change-password` | 复用 `400px` 卡片，顶部中性提示徽标说明「首次登录/重置后必须改密」。 |
| | `InitializationErrorView` | `/initialization-error` | 复用 `400px` 卡片，顶部冠线切换为 `3px solid #C92A2A` 警示红，居中清晰报错面板 + 碳黑「重试」按钮。 |
| **壳层与服务** | `ShellView` | `/` | 48px 无彩色顶栏 + 232px 侧边域/服务双区导航轨 + 流体工作区；统一线性 SVG 图标与服务上下文条。 |
| | `ServiceListView` | `/services` | 限宽 `1280px`；标题栏配服务数徽标，高密度服务表格（服务名加粗 Mono、实例数右对齐、实例 IP 列表用轻灰等宽标签组展示、行末幽灵按钮）。 |
| **服务报表主链路** | `ReportView` | `/svc/:service/{transaction,event}` | 全宽工作区；标题栏配 `TimeScope` 仪器条，Transaction 展示完整 12 列（含分位），Event 仅展示 5 列；`Fail / Failure Rate > 0` 自动红字凸显，点击整行钻取 Name。 |
| | `NameMetricsView` | `/svc/:service/{transaction,event}/:type` | 全宽工作区；面包屑式标题 `Transaction / URL / Name`，右侧 `TimeScope` + `← 返回 Type` 并排；高密度表格保持与 Type 表一致的数值配色与对齐。 |
| | `SeriesView` | `/svc/:service/{transaction,event,problem}/:type/:name` | 全宽双栏（`1fr` 主区 + `240px` Sticky 右侧筛选栏）。主区由上至下：等宽上下文路径栏 → 主趋势图（支持日/周/月环比虚线对比与断线缺口）→ `MachinePicker` → 调用取样表（含「查看 Trace」/「原始树已过期」）。右栏收纳环比复选、竖排 `TimeScope` 与统计项选择器。 |
| | `ProblemView` | `/svc/:service/problem` | 全宽 5 分类矩阵（`exception` / `long-url` / `long-sql` / `long-call` / `long-cache`）；左栏语义指示条 + 总命中数，右表对齐 `Name / Total / P99 / Samples`，`l/o/g` 无彩色明度阶梯条带一键直达 Trace。 |
| | `HeartbeatView` | `/svc/:service/host` | 全宽布局，页面标题为 Host；顶部 `TimeScope` + `MachinePicker`（仅列 JVM 实例），按「内存信息（堆/年轻代/老年代/元空间）→ GC 信息 → 线程信息」分层，3 列自适应 `MiniChart` 网格 + 实例色一致图例 + `?` 口径浮层。旧路径 `/heartbeat` 重定向到 `/host`。 |
| | `MetricView` | `/svc/:service/metric(/:metric)` | 全宽布局；列表态为自适应 `MiniChart` 卡片网格（含空轴占位与「查看详情 →」）；详情态顶部为结构化标签筛选面板（`fieldset` 标签组 + 搜索 + 一键清空 + 当前曲线口径）+ 大幅 `ReportChart` + `MERGED_OTHER` 缺口说明条。 |
| | `DependencyView` | `/svc/:service/dependency` | 全宽双栏（下游 / 上游并排），各含独立小标题与 5 列高密度表（服务名、调用次数、失败率红字高亮、平均耗时、tp99）。 |
| **调用链** | `TraceView` | `/trace/:messageId` | 限宽 `1280px`（高密瀑布流可扩展至全宽）；超期（410）显示红框横幅；正常态展示「顶部 Trace 摘要条（含慢+异常瓶颈速览）+ 双层正交树连线调用树」——跨服务节点以 `2px` 折线 + `L0/L1` 跳数标签嵌套呈现（绿已收到 / 红缺失 / 黄已过期），服务内 Span 表采用正交树枝连接父子、统一刻度耗时瀑布条（ms + %），并对**耗时长且异常**节点施加全行浅红洗底、`3px` 红边、深红粗体数值、实心红底 `慢 · 异常` 标签着重标红。 |
| **大盘与告警** | `DashboardView` | `/dashboards` | 限宽 `1280px`；无叶子组织时展示虚线空状态框；有权限时为结构化顶部创建工具栏（叶子选择 + 名称输入 + 碳黑创建按钮）+ 大盘列表表。 |
| | `DashboardDetailView` | `/dashboards/:id` | 限宽 `1280px`；上方为两列规整的「新建卡片编辑器」（服务、对象、Name、等宽公式、阈值线方向与数值），中部为卡片表格（选中行左侧 `3px` 碳黑边 + 一键创建组织告警），下方为带红色虚线阈值线的 `ReportChart`。 |
| | `AlertsView` | `/alerts` | 限宽 `1280px`；上方两列规整「告警规则编辑器」（范围、组织/服务、统计项、比较符与阈值、连接符、连续点数 X、通道勾选与未配置弱化态）+ 操作栏（预览试算 / 切换场景 / 保存）；中部为三态「预告警」面板（红触发 / 黄数据不足 / 绿不触发 + 逐分钟等宽校验列表）；下方为规则管理表（含「目标已失效」红标与启停操作）。 |
| **后台管理** | `UsersView` | `/admin/users` | 限宽 `1280px`；顶部新建账号工具条（用户名 + `PasswordField` + 碳黑按钮），下方账号表展示角色/状态徽标、首次改密标识与操作组（重置密码 / 升降管理员 / 启停）。 |
| | `OrgView` | `/admin/orgs` | 限宽 `1280px`；顶部创建根节点条，主体为带左侧缩进引导线的组织树列表（展开箭头 + 节点名 + 叶子/非叶子徽标 + 成员数 + `+` 弹层菜单与叶子 `-` 删除），展开显示缩进成员抽屉，配合高对比碳黑外框弹窗（新增子节点 / 多选账号 / 级联删除影响预览）。 |
| | `PlatformView` | `/admin/platform` | 限宽 `1280px`；双分区结构化配置面板——① 平台时区（只读灰底）与 4 项慢阈值数字输入（URL / SQL / Call / Cache，右侧带 `ms` 单位后缀）；② 外部通知通道开关区（邮件 / 钉钉 / 飞书）。 |

---

## 8. 工程落地与单测护栏 (Implementation & Test Guardrails)

在后续将本规范落地至 `front/src/styles.css` 与各 `.vue` 文件时，必须遵守以下技术护栏，确保既有自动化测试（`npm test`、`npm run flow`、`npm run build`）保持全绿：

1. **保留受测试守卫的 CSS 类名与布局规则**（详见 `front/scripts/report-width.test.mjs`、`heartbeat-grid.test.mjs`、`heartbeat-legend.test.mjs`、`metric-view.test.mjs` 等）：
   - `.workspace-panel` 保留 `max-width: 1280px`；
   - `.workspace` 保留 `padding: var(--space-6)`；
   - `.workspace-panel.service-report-panel`、`.workspace-panel.metric-panel`、`.workspace-panel.problem-panel` 保留 `width: 100%; max-width: none; min-width: 0;`；
   - `.series-layout` 保留 `grid-template-columns: minmax(0, 1fr) 240px`；
   - 5 个服务报表视图根元素保持 `<section class="workspace-panel service-report-panel">`；
   - `ShellView` 中 `domains` 顺序与首字母大写标签（`Transaction`, `Event`, `Problem`, `Host`, `Metric`, `Dependency`）不得更改。Host 的 `kind` 仍是 `HEARTBEAT`，路径 slug 是 `host`。
2. **禁止破坏数据语义**：
   - `ReportChart` 与 `MiniChart` 的 `connectNulls: false` 不可变更；
   - `ProblemView` 的 `l / o / g` 仅允许灰阶明度区分，禁止挂接状态颜色；
   - 图表颜色统一维护于 `front/src/api/palette.ts`，确保跨页色序一致。
3. **零外部 UI 框架依赖**：继续基于原生 CSS Custom Properties + Vue 3 SFC + ECharts 5 实现，保持打包体积极致轻量，无 Tailwind/Element 等重型运行时样式冲突。
