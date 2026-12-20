# Tasks — 企业 IM 入站渠道（064-enterprise-im-channels）

**Status**: 待人工评审计划后实施

> **入口与口径**：按 [plan.md](./plan.md) 与 [spec.md](./spec.md) 拆解；开工前请核验三家官方 SDK CVE 并确认 Boot 4 迁移窗口。离线桩验收与真实平台现场验收（`TC-064-06`）严格区分。

## 1. 开工与依赖（H0）

- [ ] T001 核对宪章 VII/VIII、`sableos-core/channel/` 包边界、与 004/012 `notify_channels` 的解耦边界、MDC `channel` 键白名单与 065 单活租约钩子位置。
- [ ] T002 在 Maven Central 核验飞书 `oapi-sdk`、企微智能机器人 WS SDK、钉钉 Stream SDK 的最新稳定版本、JDK 21 兼容性与 CVE 状态，登记 3 个新模块至 `pom.xml`。
  - **预期落点**：`pom.xml`、`sableos-channel-{feishu,wecom,dingtalk}/pom.xml`。

## 2. US1 — 共享入站契约与编排底座（P1，FR-001 ~ FR-005、FR-015）

- [ ] T003 [US1] 在 `sableos-core/channel/` 定义核心契约与状态模型：`InboundChannelAdapter`、`InboundMessage`、`OutboundReply`、`ChannelConnectionState`、`ChannelRouteRule`、`ChannelConfigLoader`、`ChannelAdminService`、`InboundDedupStore`。
  - **预期落点**：`sableos-core/src/main/java/com/sableos/core/channel/`。
- [ ] T004 [US1] 编写双轨 Flyway **V24** 迁移 `inbound_message_dedup`（唯一约束 `(channel_type, channel_instance_id, platform_message_id)` 与 `expires_at` 索引）并实现 `JpaInboundDedupStore`（含过期清理）。
  - **预期落点**：`sableos-storage/src/main/resources/db/migration/{sqlite,postgresql}/V24__inbound_channels.sql`、`sableos-storage/src/main/java/com/sableos/storage/channel/`。
- [ ] T005 [US1] 实现 `MarkdownChunkSplitter`：按平台单条上限在换行/段落边界切分，带 `[1/N]` 标注，检测并自动闭合/重开跨段 ```` ``` ```` 代码块围栏。
  - **预期落点**：`sableos-core/src/main/java/com/sableos/core/channel/MarkdownChunkSplitter.java`。
- [ ] T006 [US1] 实现 `InboundChannelRateLimiter`（按 `(instanceId, chatId)` 与 `(instanceId, senderId)` 滑动窗口限流）与 `allowedChatIds` / `allowedSenderIds` 白名单过滤。
  - **预期落点**：`sableos-core/src/main/java/com/sableos/core/channel/InboundChannelRateLimiter.java`。
- [ ] T007 [US1] 实现 `InboundMessageService` 编排：幂等去重、通过 `SessionManager` 生成隔离 `session_id`（禁适配器自拼）、群聊 @ 门禁与剥离、非文本友好提示零模型调用、虚拟线程异步执行（显式传播 `RuntimeContextSnapshot`）、`interactive=false` 遇审批立即拒绝、超时提示、CRLF 日志净化与全量审计。
  - **预期落点**：`sableos-core/src/main/java/com/sableos/core/channel/InboundMessageService.java`。
- [ ] T008 [US1] 编写内存 `StubChannelAdapter` 与参数化 `InboundChannelContractTest` 骨架，跑通 US1 全链路闭环。
  - **预期落点**：`sableos-core/src/test/java/com/sableos/core/channel/`。

## 3. US2 — 飞书长连接入站首跑与分段回复（P1，FR-006 / FR-007）

- [ ] T009 [US2] 实现 `FeishuEventNormalizer`：解析 `im.message.receive_v1` 事件、剥离 `@_user_*` 占位符、识别私聊/群聊与非文本媒体类型。
  - **预期落点**：`sableos-channel-feishu/src/main/java/com/sableos/channel/feishu/FeishuEventNormalizer.java`。
- [ ] T010 [US2] 实现 `FeishuMessageSender`：引用原消息回复、集成 `MarkdownChunkSplitter`、有限次指数退避重试（仅网络/429，不重跑 Agent）、出站 HTTP 强制过 `Sandbox.enforce(HTTP_REQUEST)` + `Redirect.NEVER`。
  - **预期落点**：`sableos-channel-feishu/src/main/java/com/sableos/channel/feishu/FeishuMessageSender.java`。
- [ ] T011 [US2] 实现 `FeishuChannelAdapter`：官方 `oapi-sdk` 长连接建连、回调线程零阻塞投递、指数退避 + 抖动自动重连、连接状态与脱敏错误上报、优雅停机。
  - **预期落点**：`sableos-channel-feishu/src/main/java/com/sableos/channel/feishu/FeishuChannelAdapter.java`。
- [ ] T012 [US2] 将 Feishu 档位接入参数化 `InboundChannelContractTest`，验证事件归一化、分段、沙箱/302 拦截与重连状态机。
  - **预期落点**：`sableos-channel-feishu/src/test/java/com/sableos/channel/feishu/`。

## 4. US3 — 企微与钉钉对称适配器落地（P2，FR-008 / FR-009、FR-015）

- [ ] T013 [US3] 在 `sableos-channel-wecom` 对称实现 `WeComWsClient`、`WeComEventNormalizer`、`WeComMessageSender`（强制沙箱 + `Redirect.NEVER`）。
  - **预期落点**：`sableos-channel-wecom/src/main/java/com/sableos/channel/wecom/`。
- [ ] T014 [US3] 在 `sableos-channel-wecom` 实现 `WeComChannelAdapter`（重连、非阻塞回调、状态机、优雅停机）。
  - **预期落点**：`sableos-channel-wecom/src/main/java/com/sableos/channel/wecom/WeComChannelAdapter.java`。
- [ ] T015 [US3] 在 `sableos-channel-dingtalk` 对称实现 `DingTalkStreamClient`、`DingTalkEventNormalizer`、`DingTalkMessageSender`（强制沙箱 + `Redirect.NEVER`）。
  - **预期落点**：`sableos-channel-dingtalk/src/main/java/com/sableos/channel/dingtalk/`。
- [ ] T016 [US3] 在 `sableos-channel-dingtalk` 实现 `DingTalkChannelAdapter`（重连、非阻塞回调、状态机、优雅停机）。
  - **预期落点**：`sableos-channel-dingtalk/src/main/java/com/sableos/channel/dingtalk/DingTalkChannelAdapter.java`。
- [ ] T017 [US3] 将 WeCom 与 DingTalk 档位接入参数化 `InboundChannelContractTest`，确认四档（Stub / Feishu / WeCom / DingTalk）全部绿灯。
  - **预期落点**：`sableos-channel-wecom/src/test/`、`sableos-channel-dingtalk/src/test/`。

## 5. US4 — 配置热更、连接状态观测与启动隔离（P2/P3，FR-010 ~ FR-014）

- [ ] T018 [US4] 实现 `.sableos/channels.yaml` 的 `ChannelConfigLoader` 与原子热重载：强制凭据仅接受 `env:`/`config:` 引用（拒绝明文），新配置全部校验通过后才切换运行时实例，失败保留旧运行实例；REST/日志/健康摘要全量脱敏。
  - **预期落点**：`sableos-core/src/main/java/com/sableos/core/channel/`、`sableos-boot/src/main/java/com/sableos/boot/channel/`。
- [ ] T019 [US4] 接线启动隔离与优雅停机：新增 `InboundChannelProperties` / `InboundChannelConfiguration`；仅 `GatewayCommand`（或显式 `sableos.channels.inbound.enabled=true` 的 `ServeCommand`）启动适配器；`ChatCommand` / `RunCommand` / `EvalCommand` 启动次数恒为 `0`。
  - **预期落点**：`sableos-cli/src/main/java/com/sableos/cli/command/GatewayCommand.java`、`SableOsRuntime.java`、`sableos-boot/src/main/java/com/sableos/boot/channel/`。
- [ ] T020 [US4] 实现 `ChannelAdminApiController`（`GET /api/v1/channels` 查询连接状态与脱敏错误、启停、重载，走 018 管理员鉴权与 5 字段信封）。
  - **预期落点**：`sableos-web/src/main/java/com/sableos/web/api/ChannelAdminApiController.java`。
- [ ] T021 [US4] 实现管理台 `/admin/channels` 入站渠道页（独立于 `NotifyChannelsPage.vue`）：`api/channels.ts`、`pages/InboundChannelsPage.vue`、`router/`、`i18n/messages/en.ts`；手工 `npm ci && npm run build` 刷新 `static/admin/**`（零 `v-html`）。
  - **预期落点**：`sableos-web/src/main/frontend/src/`、`sableos-web/src/main/resources/static/admin/**`。

## 6. 验收与 Harness 门禁（TC-064-01 ~ TC-064-06，H1 ~ H6）

- [ ] T022 编写并实跑 `InboundChannelIT`（SQLite）：覆盖 `TC-064-01`（并发去重与重启防重）、`TC-064-02`（路由、隔离、@ 门禁、非文本）、`TC-064-03`（分段围栏与沙箱/302 拦截）、`TC-064-04`（重连与无人值守审批拒挂）、`TC-064-05`（轻命令零连接、非法热更保留旧实例、零凭据泄露）。
  - **预期落点**：`sableos-boot/src/test/java/com/sableos/boot/channel/InboundChannelIT.java`。
- [ ] T023 编写并实跑 `InboundChannelPostgresIT`（真实 PostgreSQL 16）：覆盖 V23→V24 迁移与跨重启幂等去重一致性。
  - **预期落点**：`sableos-boot/src/test/java/com/sableos/boot/channel/InboundChannelPostgresIT.java`。
- [ ] T024 浏览器核对 `/admin/channels`（状态展示、启停、重载、EN/ZH 切换、零 `v-html`、零控制台错误）并确认与 `NotifyChannelsPage.vue` 无混淆。
- [ ] T025 跨功能回归与全局门禁：实跑 `Notify*Test`、`HttpClientRedirectTest`、`SessionManagerTest`、`ArchitectureTest`、`mvn -B clean verify` 与 CI OWASP（核验三家 SDK CVE）。
- [ ] T026 验收留证：产出 `specs/064-enterprise-im-channels/acceptance-report.md`，严格区分离线桩契约通过与待外部凭据的 `TC-064-06` 真实平台现场验收。
