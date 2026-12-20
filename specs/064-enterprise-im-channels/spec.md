# 功能规格 — 企业 IM 入站渠道（飞书 / 企微 / 钉钉）

**Feature**: `064-enterprise-im-channels`

**Created**: 2026-12-20

**Status**: Draft

**模块**: `sableos-core/channel/`（共享契约与编排）+ `sableos-channel-feishu` + `sableos-channel-wecom` + `sableos-channel-dingtalk`（parent POM 新增 3 个模块）

**Flyway 迁移**: 预留 **V24**（SQLite + PostgreSQL 双轨）

**Input**: [TechnicalSolution.md §10](../../docs/TechnicalSolution.md)、[DemandAnalysis.md](../../docs/DemandAnalysis.md)、[constitution.md 原则 VII / VIII](../../.specify/memory/constitution.md)、[ROADMAP-062-065](../ROADMAP-062-065.md)。

---

## 背景与目标

当前 SableOS 已有 CLI、REST/SSE 与管理台三个入站交互入口，并通过通用 Webhook（004 / 012）提供出站通知。`sableos gateway` 命令已经存在，但尚未接入真实的企业 IM 入站对话能力。

本规格交付**统一入站渠道核心契约与编排**（置于 `sableos-core/channel/`）以及**飞书、企业微信、钉钉三个对称的独立适配器模块**。三家均优先采用**官方长连接 / Stream 模式**（免公网回调 IP、免入站验签），所有出站回复过沙箱白名单，所有执行复用既有 `AgentService` + `RunCoordinator` + 双审计链路。

### 架构红线（非协商）

1. **新增渠道只加模块、不改 `sableos-core` 业务循环（宪章原则 VIII）**：`InboundChannelAdapter`、`InboundMessage`、`OutboundReply`、`InboundMessageService`、`ChannelConfigLoader` 放 `sableos-core/channel/`；三家 SDK 细节严禁泄漏到 core。
2. **与通用 Webhook 出站通知解耦**：004 / 012 的 `notify_channels` 继续服务主动推送；本规格负责**双向入站对话**，两者互不混用配置表。
3. **凭据零明文入库、零回显、零日志泄露**（延续 028 凭据铁律）：`.sableos/channels.yaml` 中所有密钥只接受 `env:` / `config:` 引用。
4. **出站调用强制过沙箱（宪章原则 VII）**：所有向 IM 平台发送回复的 HTTP 请求必须经 `Sandbox.enforce(HTTP_REQUEST)` 与 `Redirect.NEVER`（TD-004）。
5. **非阻塞回调与防死挂**：长连接 SDK 回调线程绝不直接同步跑 LLM / 工具；统一投递虚拟线程异步执行（显式传播 `RuntimeContextSnapshot`）；首版入站运行默认 `interactive=false`，命中需审批工具时立即拒绝并引导至管理台，绝不把 IM 消息挂死等待。

---

## User Scenarios & Testing

### User Story 1 — 共享入站契约与编排底座（Priority: P1）

作为架构师与平台扩展者，我希望 `sableos-core/channel/` 提供统一的入站契约、幂等去重、私聊/群聊会话隔离、@ 机器人剥离、限流、非文本提示和完整审计，使任何新 IM 渠道只需实现极薄的适配器模块即可接入整台底座。

**优先级依据**: 共享编排避免三家适配器各写一套去重、路由与会话逻辑导致行为漂移。

**Independent Test**: 无需任何外部 IM 账号，用内存 `StubChannelAdapter` 跑通完整编排：验证重复 `platformMessageId` 仅运行 1 次、私聊按 `senderId` 隔离、群聊仅响应 @ 且剥离 @ 占位符、纯图片/语音返回友好提示零模型调用、运行审计带 `channel` 与 `traceId`。

**Acceptance Scenarios**:

1. **Given** 同一 `(channelType, channelInstanceId, platformMessageId)` 连续投递两次（模拟断线重发），**When** `InboundMessageService` 处理，**Then** 仅第一次触发 `AgentService` 与出站回复，第二次幂等丢弃并记去重日志。（FR-002）
2. **Given** 群聊消息 `mentionedBot=false`，**When** 策略要求 `requireMentionInGroup=true`（默认），**Then** 静默忽略、零模型调用；当 `mentionedBot=true` 时，剥离 `@机器人名` 前缀后送入 `chatId` 专属会话。（FR-003、FR-004）
3. **Given** 两个不同用户各自私聊同一机器人，**When** 并发发送消息，**Then** 会话 ID 严格按 `channel:<type>:<instance>:<chatType>:<targetId>:<agent>` 隔离，历史与审计零串话。（FR-003）

---

### User Story 2 — 飞书长连接入站首跑与分段回复（Priority: P1）

作为飞书用户，我希望在私聊或群聊 @ 飞书机器人后收到 Agent 的真实回复，超长答复自动分段并引用原消息，断线后自动重连且无需暴露公网回调端口。

**优先级依据**: 飞书为首个参考适配器（《技术方案》§10），用于验证官方长连接 SDK 与参数化契约测试集。

**Independent Test**: 离线通过 `FeishuEventNormalizer` / `FeishuMessageSender` / `FeishuChannelAdapter` 桩测试覆盖 `im.message.receive_v1` 事件解析、@ 剥离、非文本识别、超长分段（按字节/字符安全边界）、沙箱白名单拦截与指数退避重连；现场凭据验收单列。

**Acceptance Scenarios**:

1. **Given** 配置合法飞书长连接实例（凭据用 `env:` 引用），**When** `sableos gateway` 启动并收到 `im.message.receive_v1`，**Then** 归一化为 `InboundMessage`、交 `InboundMessageService` 执行，回复通过 `FeishuMessageSender` 以 `reply` 方式引用原消息发送。（FR-006、FR-007）
2. **Given** Agent 回复超过平台单条消息长度上限，**When** 出站发送，**Then** 在换行/段落边界自动切分为多段按序发送（带 `[1/N]` 标注，避免破坏 Markdown 代码块围栏）。（FR-007）

---

### User Story 3 — 企微与钉钉对称适配器落地（Priority: P2）

作为使用企业微信或钉钉的企业用户，我希望以与飞书完全一致的配置方式、路由规则、会话语义和重连保障接入企微智能机器人和钉钉 Stream 机器人。

**优先级依据**: 对称复用 `sableos-core/channel/` 证明扩展架构真正落地，同时覆盖国内主流办公 IM。

**Independent Test**: 复用同一套参数化 `InboundChannelContractTest`（Stub / Feishu / WeCom / DingTalk 四档），离线桩验证三家全部满足相同契约。

**Acceptance Scenarios**:

1. **Given** 企微 / 钉钉长连接事件到达，**When** 经各自 `EventNormalizer` 归一化后进入 `InboundMessageService`，**Then** 去重、路由、@ 门禁、分段回复、沙箱拦截、审计字段与飞书档完全一致。（FR-008、FR-009）

---

### User Story 4 — 配置热更、连接状态观测与启动隔离（Priority: P2 / P3）

作为运维人员，我希望通过 `.sableos/channels.yaml` 管理多个渠道实例和路由规则并支持热重载；在管理台与 REST 接口查看每个实例的连接状态与脱敏错误；同时确保 `chat`/`run`/`eval` 命令绝不误启长连接。

**Independent Test**: 修改 `channels.yaml` 并调用重载端点验证新路由生效、非法凭据引用（明文）被拒且不影响旧实例；分别跑 `sableos run`、`sableos chat`、`sableos eval` 确认长连接启动次数为 0；在管理台 `/admin/channels` 检查状态展示与启停操作。

**Acceptance Scenarios**:

1. **Given** 启动命令为 `sableos run` / `sableos chat` / `sableos eval`，**When** 即使 `.sableos/channels.yaml` 中存在已启用渠道，**Then** 入站适配器启动次数恒为 `0`。（FR-010）
2. **Given** `channels.yaml` 某实例配置了明文 secret（非 `env:`/`config:` 前缀），**When** 加载或热更校验，**Then** 拒绝该实例并报告脱敏原因，不覆盖正在运行的合法实例。（FR-011、FR-012）

---

### Edge Cases

- **平台重投 / 乱序 / 重复建连**：V24 `inbound_message_dedup` 唯一约束作为最终幂等屏障；同一 `platformMessageId` 若前次仍在执行，后到请求直接返回忽略。
- **回复失败 / 限流 (HTTP 429)**：单段发送支持有限次指数退避重试（仅对可重试网络/429 错误），最终失败记录错误摘要供对账，不重跑 Agent（避免重复工具副作用）。
- **Markdown 代码块跨分段**：超长消息分段器检测未闭合 ```` ``` ```` 围栏，必要时在前段补闭合、后段补开启。
- **群聊防滥用 / 限流**：支持按 `(channelInstanceId, chatId)` 与 `(channelInstanceId, senderId)` 配置滑动窗口限流（例如每分钟 N 条），超限返回简洁提示且不调模型。
- **运行超时与取消**：单次 IM 入站运行沿用 `RunCoordinator` 超时上限（默认可配 `60s`），超时后发送「处理超时，请稍后重试或缩小问题范围」提示。
- **MDC 白名单对齐**：新增入站 `channel` 取值（`feishu` / `wecom` / `dingtalk`）沿用既有 MDC `channel` 键（`AGENTS.md` §5.3），无需额外新增 MDC 键；所有入站外部文本进日志前一律 CRLF 净化。
- **优雅停机**：收到 `ContextClosedEvent` 时先停收新消息、等待在途回复在有界超时内收敛，再关闭长连接客户端，避免容器停机卡死。

---

## Requirements

### Functional Requirements

- **FR-001** 在 `sableos-core/channel/` 定义核心契约：`InboundChannelAdapter`、`InboundMessage`、`OutboundReply`、`ChannelConnectionState`、`ChannelRouteRule`、`ChannelConfigLoader`、`ChannelAdminService`、`InboundMessageService`。
- **FR-002** 基于 V24 `inbound_message_dedup` 表实现跨重启持久化幂等去重，唯一键 `(channel_type, channel_instance_id, platform_message_id)`，支持按 TTL（默认 7 天）清理过期记录。
- **FR-003** 会话标识统一经 `SessionManager` 生成，严禁适配器自拼 `session_id`；私聊按 `(instanceId, senderId, profile)` 隔离，群聊默认按 `(instanceId, chatId, profile)` 隔离（可选 `threadId` 线程模式）。
- **FR-004** 群聊默认 `requireMentionInGroup=true`；命中 @ 后剥离平台 @ 标记与多余空白；空正文或仅含不支持媒体类型时直接回复可读提示，零模型调用。
- **FR-005** 编排层统一投递虚拟线程调用 `AgentService` + `RunCoordinator`（`interactive=false`、`entryPoint=channel_<type>`、`channel=<type>`），全量写入 `runs`、`llm_calls`、`tool_invocations` 审计与 W3C `traceId`；命中需审批工具明确拒绝并附可读提示。
- **FR-006** `sableos-channel-feishu` 使用官方 `oapi-sdk` 长连接订阅 `im.message.receive_v1`，实现 `FeishuEventNormalizer`、`FeishuMessageSender`、`FeishuChannelAdapter`（自动重连 + 指数退避 + 抖动）。
- **FR-007** 三家 `MessageSender` 出站 HTTP 一律经 `Sandbox.enforce(HTTP_REQUEST)` 与 `Redirect.NEVER`；超长消息自动按平台上限（可配，如飞书/钉钉/企微各自默认值）在安全边界分段并保持代码块完整。
- **FR-008** `sableos-channel-wecom` 对称实现企微智能机器人长连接（`WeComWsClient`、`WeComEventNormalizer`、`WeComMessageSender`、`WeComChannelAdapter`）。
- **FR-009** `sableos-channel-dingtalk` 对称实现钉钉 Stream 长连接（`DingTalkStreamClient`、`DingTalkEventNormalizer`、`DingTalkMessageSender`、`DingTalkChannelAdapter`）。
- **FR-010** 仅 `sableos gateway`（或显式设 `sableos.channels.inbound.enabled=true` 的 `serve`）启动入站适配器；`chat` / `run` / `eval` 绝不连接任何 IM。
- **FR-011** 配置源为 `${sableos.root:.sableos}/channels.yaml`，支持校验后原子热重载（先校验新配置全部合法再替换运行时实例，失败保留旧运行实例）。
- **FR-012** 凭据仅允许 `env:<VAR>` 或 `config:<key>` 引用，拒绝明文密钥；REST、管理台、日志与健康摘要一律脱敏，绝不回显凭据值。
- **FR-013** 支持按实例/用户/群聊配置白名单（`allowedChatIds` / `allowedSenderIds`，可选）与频率限制（默认启用合理保护值），阻止未授权群聊消耗模型额度。
- **FR-014** REST API（`/api/v1/channels` 查询连接状态、最近脱敏错误、启停、重载，走 018 管理员鉴权）+ 管理台状态页（可在现有「通知渠道」旁独立增设「入站渠道」页，避免与通用 Webhook 混淆）。
- **FR-015** 提供统一参数化契约测试集 `InboundChannelContractTest`，至少覆盖 Stub / Feishu / WeCom / DingTalk 四档；双轨 Flyway **V24** 迁移（SQLite + PostgreSQL）。

### 配置样例（`.sableos/channels.yaml`）

```yaml
channels:
  - id: feishu-main
    type: feishu
    enabled: false
    appId: "env:FEISHU_APP_ID"
    appSecret: "env:FEISHU_APP_SECRET"
    requireMentionInGroup: true
    allowedChatIds: []
    allowedSenderIds: []
    rateLimitPerMinute: 20
    runTimeoutSeconds: 60
    routes:
      - match:
          chatType: DM
        profile: general-assistant
      - match:
          chatType: GROUP
          chatId: "oc_xxx"
        profile: support-specialist
```

### Flyway V24 表结构

| 表名 | 关键字段 | 说明 |
| --- | --- | --- |
| `inbound_message_dedup` | `id` (PK), `channel_type`, `channel_instance_id`, `platform_message_id`, `session_id`, `run_id`, `status` (`ACCEPTED`/`REPLIED`/`IGNORED`/`FAILED`), `error_summary`, `received_at`, `expires_at` | 唯一索引 `(channel_type, channel_instance_id, platform_message_id)`；按 `expires_at` 定期清理 |

---

## Success Criteria

- **SC-001** 参数化契约测试集（Stub + 飞书 + 企微 + 钉钉）100% 通过：去重、隔离、@ 剥离、非文本提示、分段、沙箱拦截、重连状态机与脱敏全覆盖。（FR-001 ~ FR-009、FR-015）
- **SC-002** `chat` / `run` / `eval` 启动入站适配器次数为 0；`channels.yaml` 热重载零中断且非法/明文凭据配置被拒。（FR-010 ~ FR-012）
- **SC-003** SQLite 与 PostgreSQL 16 均通过 V23→V24 迁移及跨重启去重验证。（FR-002、FR-015）
- **SC-004** 所有出站 HTTP 请求受沙箱域名白名单与 `Redirect.NEVER` 约束，未授权域名访问次数为 0。（FR-007）
- **SC-005** 真实平台现场验收（**独立门禁，需真实测试应用凭据**）：飞书 / 企微 / 钉钉各自完成私聊 + 群 @ + 长文本分段 + 断网重连的实机收发与 `runId` 审计对账。

---

## Assumptions & 跨规格衔接

- 飞书 / 企微 / 钉钉三个模块相互独立，可按优先级先落地 `sableos-core/channel/` + `sableos-channel-feishu`，再并行补齐企微与钉钉。
- 官方 SDK 的依赖版本与 CVE 须在开工前通过 Maven Central 核验并过 OWASP Dependency-Check 门禁（H3）。
- 在 065 多节点模式下，每个 `(channel_type, channel_instance_id)` 通过集群租约实现**单活长连接**，防止多节点同时消费同一事件流（见 [065](../065-multi-node-deployment/spec.md)）。

---

## Harness 与完成门禁

### 验收用例

| 用例 | 优先级与类型 | 需求追溯 | 前置与测试数据 | 执行步骤 | 通过判据 | 实跑状态 |
| --- | --- | --- | --- | --- | --- | --- |
| TC-064-01 · 幂等去重与重启防重 | P1 / 并发、持久化 | FR-002、SC-001、SC-003 | 两个独立上下文共享 SQLite / PG | 并发投递同 `platformMessageId` 两次，重启后再投一次 | 仅 1 次 `AgentService` 执行与回复，审计与去重行一致 | 待实现 |
| TC-064-02 · 路由、私聊/群聊隔离与 @ 门禁 | P1 / 边界、权限 | FR-003、FR-004、SC-001 | Stub + 三家 Normalizer | 分别投递双用户私聊、未 @ 群聊、@ 群聊、纯图片/语音 | 私聊零串话；未 @ 与非文本零模型调用；@ 被准确剥离 | 待实现 |
| TC-064-03 · 分段回复、代码块与沙箱拦截 | P1 / 安全、边界 | FR-007、SC-004 | 本地 HTTP 桩 + 白名单配置 | 构造含跨段代码围栏的超长答复；再配置非白名单域名与 302 跳转 | 多段顺序发送且围栏成对；非白名单/302 目标服务 0 次命中 | 待实现 |
| TC-064-04 · 断线重连与无人值守审批 | P1 / 恢复、策略 | FR-005、FR-006 ~ FR-009 | 模拟断开 + 命中需审批工具 | 触发断线验证指数退避重连与状态切换；触发 `shell` 审批工具 | 重连成功不丢后续消息；审批工具立即拒绝不挂死回调 | 待实现 |
| TC-064-05 · 启动隔离、热重载与凭据门禁 | P1 / 安全、运维 | FR-010 ~ FR-014、SC-002 | 含明文密钥的新 `channels.yaml` | 分别跑 `run`/`chat`/`eval`；热更非法配置；调 `/api/v1/channels` | 轻命令零连接；非法热更保留旧实例；响应与日志零凭据泄露 | 待实现 |
| TC-064-06 · 真实平台端到端（需凭据） | P2 / 现场验收 | SC-005 | 真实飞书/企微/钉钉测试应用 | 私聊、群 @、长回复分段、断网恢复，核对平台与 `runId` 审计 | 三家实机收发与审计一一对账 | 待外部凭据 |

### 完成检查表

- [ ] **H0 开工与依赖** 核对宪章 VII/VIII、`sableos-core/channel/` 包边界、三家 SDK 官方长连接支持情况。
- [ ] **H1 设计保真** 核对与 004/012 `notify_channels` 解耦、启动入口隔离、非阻塞虚拟线程调度。
- [ ] **H2 跨功能回归** 回归 `Notify*Test`、`HttpClientRedirectTest`、`SessionManagerTest`、`ArchitectureTest`。
- [ ] **H3 依赖核实** 核验飞书 `oapi-sdk`、企微 WS SDK、钉钉 Stream SDK 的版本、JDK 21 兼容与 CVE。
- [ ] **H4 全局不变量** 无 `synchronized` 阻塞 IO、不注册第二个 `TaskDecorator`、CRLF 净化、出站沙箱 + `Redirect.NEVER`、零明文凭据。
- [ ] **H5 实现质量** `mvn -B clean verify`（含参数化 4 档契约测试与 PG 16 V24）全绿，CI OWASP 绿灯。
- [ ] **H6 验收与留证** 补齐 `acceptance-report.md`，严格区分离线桩契约通过与真实平台现场验收。
