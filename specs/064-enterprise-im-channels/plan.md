# 实施计划 · 企业 IM 入站渠道（飞书 / 企微 / 钉钉）

**Feature** `064-enterprise-im-channels` · **工作分支** `docs/p2-specs` · **日期** 2026-12-20 · **输入** [规格](spec.md)

## Summary

在 `sableos-core/channel/` 交付统一的双向入站渠道契约、幂等去重、私聊/群聊会话隔离、@ 剥离、限流、非阻塞虚拟线程调度与 Markdown 分段器，并新增三个对称的独立适配器模块 `sableos-channel-feishu`、`sableos-channel-wecom`、`sableos-channel-dingtalk`（parent POM 第 12–14 模块）。三家均优先采用官方长连接 / Stream 模式（免公网回调端口），出站 HTTP 强制过 `Sandbox` 白名单与 `Redirect.NEVER`，凭据零明文入库，仅 `sableos gateway`（或显式启用开关的 `serve`）启动长连接。底层新增双轨 Flyway **V24** 迁移 `inbound_message_dedup`。

- **US1（P1）** 共享入站契约与编排底座（用内存 `StubChannelAdapter` 零外部账号跑通全链路）。
- **US2（P1）** 飞书长连接首跑（`oapi-sdk` 订阅 `im.message.receive_v1`、引用回复、代码围栏安全分段、指数退避重连）。
- **US3（P2）** 企微与钉钉对称适配器落地，共享参数化四档 `InboundChannelContractTest`。
- **US4（P2/P3）** `.sableos/channels.yaml` 原子热重载、凭据引用强制检查、`chat`/`run`/`eval` 零连接隔离、REST `/api/v1/channels` 与管理台 `/admin/channels` 入站状态页。

## Technical Context

| 维度 | 设计 |
| --- | --- |
| 运行时与构建 | JDK 21，Spring Boot 3.5.16（开工前建议评估 Boot 4 迁移窗口，见 [ROADMAP](../ROADMAP-062-065.md) §3），新增 3 个独立模块（`sableos-channel-{feishu,wecom,dingtalk}`） |
| 存储与迁移 | 双轨 `V24__inbound_channels.sql`：`inbound_message_dedup` 表，唯一约束 `(channel_type, channel_instance_id, platform_message_id)`，TTL 默认 7 天 |
| 依赖核实 | 开工前在 Maven Central 核验飞书 `oapi-sdk`、企微智能机器人 WS SDK、钉钉 Stream SDK 的版本、JDK 21 兼容性与 CVE（过 CI OWASP） |
| 并发与调度 | SDK 回调线程零阻塞，统一投递虚拟线程执行（显式传播 `RuntimeContextSnapshot`，不注册第二个 `TaskDecorator`）；阻塞 IO 禁用 `synchronized`；首版入站运行 `interactive=false` |
| 安全边界 | 凭据仅允许 `env:` / `config:` 引用（拒绝明文）；出站 HTTP 一律 `Sandbox.enforce(HTTP_REQUEST)` + `Redirect.NEVER`（TD-004）；入站文本入日志前字面 `replaceAll("[\r\n]", "_")` |
| 可观测与隔离 | 沿用既有 MDC `channel` 白名单键（取值 `feishu`/`wecom`/`dingtalk`）；`sableos run`/`chat`/`eval` 启动入站适配器次数恒为 `0` |
| 契约与测试 | 统一参数化 `InboundChannelContractTest`（Stub / Feishu / WeCom / DingTalk 四档）+ SQLite/PG 16 双库 V24 IT；真实平台实机联调单列 `TC-064-06` 门禁 |

## Constitution Check

| 原则 | Phase 0 门槛 | Phase 1 复核 |
| --- | --- | --- |
| I | 同一 JDK 21 / Boot 3 单体 | 零额外消息队列或回调网关；官方长连接内嵌在 `gateway`/`serve` 进程 |
| II | 保留自实现 ReAct | 编排层直接调用既有 `AgentService` + `RunCoordinator` |
| III | 禁用 Spring AI 自动工具执行 | 渠道层仅做协议归一化与消息收发，不触碰工具执行链 |
| IV | 保留显式 Provider 映射 | 路由规则映射到已有 `Profile`，沿用其显式 `provider` 配置 |
| V | Tool 保持单模块 | 三个入站渠道各自独立模块，不并入 `sableos-tool`，也不与 004/012 通知混表 |
| VI | 审计继续落库 | 全量写入 `runs`、`llm_calls`、`tool_invocations` 与 `traceId`；去重状态落 V24 |
| VII | 沿用 Sandbox | 所有出站 IM HTTP 调用强制经 `Sandbox.enforce(HTTP_REQUEST)` + `Redirect.NEVER` |
| VIII | 新增渠道只加模块不改 core 循环 | 共享契约下沉 `sableos-core/channel/`；三家 SDK 细节严禁泄漏到 core |
| IX | US1–US4 各可独立验收 | 离线四档契约测试与 `TC-064-01`..`TC-064-05` 独立闭环；实机凭据验收单列 `TC-064-06` |

前后两次核对无宪章例外。

## Project Structure

### 规格产物

```text
specs/064-enterprise-im-channels/
├── spec.md
├── plan.md
└── tasks.md
```

### 实施落点

| 模块与路径 | 计划 |
| --- | --- |
| `pom.xml` | 登记第 12–14 模块：`sableos-channel-feishu`、`sableos-channel-wecom`、`sableos-channel-dingtalk` 及核验后的 SDK 版本 |
| `sableos-core/src/main/java/com/sableos/core/channel/` | 新增 `InboundChannelAdapter`、`InboundMessage`、`OutboundReply`、`ChannelConnectionState`、`ChannelRouteRule`、`ChannelConfigLoader`、`ChannelAdminService`、`InboundMessageService`、`InboundDedupStore`、`MarkdownChunkSplitter`、`InboundChannelRateLimiter` |
| `sableos-storage/src/main/resources/db/migration/{sqlite,postgresql}/V24__inbound_channels.sql` | 双轨 V24 迁移：`inbound_message_dedup` 表与唯一索引、过期索引 |
| `sableos-storage/src/main/java/com/sableos/storage/channel/` | 新增 `InboundMessageDedupEntity`、`InboundMessageDedupRepository`、`JpaInboundDedupStore`（含按 `expires_at` 清理） |
| `sableos-channel-feishu/` | `FeishuEventNormalizer`、`FeishuMessageSender`、`FeishuChannelAdapter`（`oapi-sdk` 长连接订阅 `im.message.receive_v1`、指数退避重连 + 抖动） |
| `sableos-channel-wecom/` | `WeComWsClient`、`WeComEventNormalizer`、`WeComMessageSender`、`WeComChannelAdapter`（对称实现） |
| `sableos-channel-dingtalk/` | `DingTalkStreamClient`、`DingTalkEventNormalizer`、`DingTalkMessageSender`、`DingTalkChannelAdapter`（对称实现） |
| `sableos-boot/src/main/java/com/sableos/boot/channel/` | 新增 `InboundChannelProperties`、`InboundChannelConfiguration`（含优雅停机监听 `ContextClosedEvent` 与 065 单活租约扩展钩子） |
| `sableos-cli/src/main/java/com/sableos/cli/command/GatewayCommand.java`、`SableOsRuntime.java` | 仅 `GatewayCommand`（或显式开关的 `ServeCommand`）启动入站适配器；`ChatCommand` / `RunCommand` / `EvalCommand` 严格隔离 |
| `sableos-web/src/main/java/com/sableos/web/api/ChannelAdminApiController.java` | 交付 `GET /api/v1/channels`、启停、重载与脱敏错误查询（018 管理员鉴权 + 5 字段信封） |
| `sableos-web/src/main/frontend/src/` | 新增 `api/channels.ts`、`pages/InboundChannelsPage.vue`（独立于 `NotifyChannelsPage.vue`）、更新 `router/` 与 `i18n/messages/en.ts`；构建刷新 `static/admin/**` |
| `sableos-core/src/test/java/com/sableos/core/channel/`、`sableos-boot/src/test/java/com/sableos/boot/channel/` | 参数化 `InboundChannelContractTest`（Stub / Feishu / WeCom / DingTalk 四档）及 `InboundChannelPostgresIT`（PG 16 V24） |

### 依赖与顺序

1. **H0**：评估 Boot 4 迁移前置窗口；核验三家官方长连接 SDK 版本、JDK 21 兼容性与 CVE；确认与 004/012 `notify_channels` 零混用。
2. **US1**：先完成 `sableos-core/channel/` 契约、`MarkdownChunkSplitter`、`InboundChannelRateLimiter`、V24 双轨迁移与 `JpaInboundDedupStore`，用 `StubChannelAdapter` 跑通编排与审计。
3. **US2**：交付 `sableos-channel-feishu`（参考适配器）并通过 Stub + Feishu 两档契约测试与沙箱/重定向拦截验证。
4. **US3**：对称交付 `sableos-channel-wecom` 与 `sableos-channel-dingtalk`，跑通四档参数化 `InboundChannelContractTest`。
5. **US4**：交付 `.sableos/channels.yaml` 热重载与凭据门禁、`GatewayCommand` 启动隔离、`/api/v1/channels` 与 `/admin/channels` 页面并构建入库。
6. **验证**：实跑 `TC-064-01`..`TC-064-05`（含 PG 16 V24）、回归测试与 `mvn -B clean verify`；具备真实测试应用凭据后单独闭环 `TC-064-06`。

## Complexity Tracking

无需宪章例外。长连接模式省去公网回调暴露与入站验签复杂度；参数化契约测试集确保三家适配器行为严格对称、无漂移。
