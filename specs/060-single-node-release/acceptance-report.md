# v0.2.0 单机内核验收与待办

> 2026-12-19。范围为 JDK 21、单个 Spring Boot 进程、9 个 Maven 模块和默认 SQLite。双数据库迁移脚本到 V22。外部收件与真实模型效果单独验收。历史课件及早期报告保留当时的结论。

## 1. P0 发布门槛

任何一项不通过都暂停发布。候选与合入后的 CI 结论按提交在 [Actions](https://github.com/wychmod/sableos/actions/workflows/ci.yml) 核对，官网以 [Pages](https://github.com/wychmod/sableos/actions/workflows/pages.yml) 为准。标签、正式包和校验清单以 [Release](https://github.com/wychmod/sableos/releases/tag/v0.2.0) 为准。

| 项目 | 可复核证据 |
| --- | --- |
| 基线与架构 | 从 `7a3c24a` 延续 039 Shell 和 040 审批复检，保留 037 新增现场判据。运行时约束、真实入口和规划见[技术方案](../../docs/TechnicalSolution.md)。 |
| 本地全量构建 | Windows、JDK 21、`mvn -B clean verify`。按 TEST-*.xml 汇总，Surefire 2,329 项含 1 项跳过，Failsafe 8 项，无失败或错误。合计 2,336 项通过。跳过的是 `ArtifactRetentionPostgresIT`，未据此认定 PostgreSQL 通过。 |
| 管理台与官网 | 管理台 `npm ci` 和 `npm run build`。官网以 Chrome 验证中英文、深浅主题、360 / 390 / 768 / 1440 px 共 16 组宽度，无水平溢出和站外资源请求。另测键盘切换、复制、锚点、偏好保存。截图来自隔离的 mock 工作区。 |
| 离线端到端 | [verify.py](../../examples/quickstart/verify.py) 从临时目录核对版本、无效 Agent 退出码、单次执行、健康、管理台、Swagger、OpenAPI、会话 401 和认证请求 200。两次写入的记忆可读，停服后按两个会话分别查得 2 条模型、1 条工具审计。 |
| CI 与独立部署 | Ubuntu 完整质量门禁、三平台沙箱和 Shell 聚焦测试、独立 OWASP 扫描。另一个 Ubuntu runner 不检出代码，只取同一批 JAR、脚本和 SHA256SUMS，验证哈希后从空工作区运行。 |
| 正式交付 | 核对候选及 main 的工作流与提交，使用验证过的 main 构建物，发布后回读下载物、校验值及官网。 |

## 2. P1 优先跟进

以下项目没有完整的本版现场证据，或仍需后续实现，不作为此次单机内核的 P0 门槛。**2026-12-20 进展**：本地可验证的 P1 项目（SQLite 并发、PostgreSQL 16、4 小时长稳、管理台 Hook/运行详情、回环默认、`suite-001@2` 离线评测与 036/037 机制复核）已完成并记入 [061 验收报告](../061-single-node-reliability/acceptance-report.md) 与 [Boot 4 迁移清单](../061-single-node-reliability/boot4-migration-checklist.md)；016 T005 与真实模型/Mem0 验收仍待外部资源。

| 事项 | 完成判据 |
| --- | --- |
| [016 T005](../016-lesson31-demos/tasks.md) | 三个业务 Agent 在北京时间 08:00 / 09:00 / 09:30 向真实目标渠道连续两个自然日送达，按执行、会话、审计及接收端记录对账。另由独立使用者在 30 分钟内完成部署。 |
| [036 T013–T015](../036-session-plan-progress/tasks.md) | 管理台实时进度、清空与归档，部分完成后重启续做，跨文件、替代搜索和简单查询三个真实模型场景。 |
| [037 T016](../037-tool-contracts-and-search-efficiency/tasks.md) | 已跟踪文件编辑、新文件写读运行、同一测试先失败再通过、批准后拒绝、两次写入分别审批、编辑和测试命令分别审批。每步按 runId 查实际执行和拒绝记录。 |
| 外部服务及性能 | 对已授权的 DeepSeek / Kimi 等真实模型和可选 Mem0 单独联调。在 PostgreSQL 实例验证 V22 迁移、保留与恢复。实测 10 个 Agent 连续 4 小时、100 并发会话、创建 P99 小于 200 ms 和内部转发小于 50 ms。 |
| 依赖和暴露面 | 按[既有抑制记录](../../config/dependency-check-suppressions.xml)跟进 Boot 4 迁移与复测，逐项移除已不需要的例外。管理接口在部署侧限制访问，完整身份治理另排。 |
| 运维体验与评测 | 管理台补齐 Hook 配置、恢复校验、费用与委派查看。扩充[固定评测](../../evals/suite-001/README.md)的任务覆盖，并用真实模型复测基线。 |

## 3. P2 后续扩展

- 人格库、知识库与飞书 / 企微 / 钉钉入站模块。现有出站通知与入站渠道分开验收。
- 跨 Agent 和异步委派的业务场景、A2A 与多节点协作。多副本部署前先处理 [TD-003](../../docs/TECH_DEBT.md) 中的调度、进程内状态与并发问题。
- 多租户、SSO、完整 RBAC、容器级执行隔离。需要这些能力的环境应先满足相应部署条件。
