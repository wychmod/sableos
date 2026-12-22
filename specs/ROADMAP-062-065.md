# SableOS P2 扩展路线图（062–065）

> **状态**：规划与任务已就绪，待人工评审后实施（2026-12-20） · **基线**：`v0.2.0` + `061`（`main@4f8d05a`，9 个模块，Flyway 双轨 **V22**）。
>
> 本路线图覆盖蓝图中尚未建库的 5 个目标模块（`sableos-persona`、`sableos-knowledge`、`sableos-channel-feishu`、`sableos-channel-wecom`、`sableos-channel-dingtalk`）与多节点高可用部署能力（清偿 `TD-003`）。4 项规格均已完成 `spec.md`、`plan.md` 与 `tasks.md`，**当前处于 Spec-Kit 人工复核软停点**；评审通过后再逐项推进 `analyze` → `implement`。

---

## 1. 规格总览与模块扩张路径（9 → 14 模块）

| 顺序 | 规格 | 文档进度 | 新增模块 / 改动范围 | Flyway 预留 | 核心前置 | 风险与外部依赖 |
| --- | --- | --- | --- | --- | --- | --- |
| 01 | [062 人格库](./062-persona-library/spec.md) | [plan](./062-persona-library/plan.md) · [tasks](./062-persona-library/tasks.md)（待评审） | `sableos-persona`（第 **10** 模块） | 无迁移 | 无 | 最低风险、纯文件系统 copy-in，可作为 P2 首交付 |
| 02 | [063 知识库](./063-knowledge-base/spec.md) | [plan](./063-knowledge-base/plan.md) · [tasks](./063-knowledge-base/tasks.md)（待评审） | `sableos-core/knowledge/` + `sableos-knowledge`（第 **11** 模块） | **V23**（双轨） | 019、021、048 | 中等；需核验 PDF 解析库与可选 embedding 厂商 |
| 03 | [064 企业 IM 入站渠道](./064-enterprise-im-channels/spec.md) | [plan](./064-enterprise-im-channels/plan.md) · [tasks](./064-enterprise-im-channels/tasks.md)（待评审） | `sableos-core/channel/` + `sableos-channel-feishu` + `sableos-channel-wecom` + `sableos-channel-dingtalk`（第 **12–14** 模块） | **V24**（双轨） | 007、018、028 凭据铁律 | 中高；离线桩可先闭环，实机验收依赖三家测试应用凭据 |
| 04 | [065 多节点高可用部署](./065-multi-node-deployment/spec.md) | [plan](./065-multi-node-deployment/plan.md) · [tasks](./065-multi-node-deployment/tasks.md)（待评审） | `sableos-core` SPI + `sableos-storage` + `sableos-boot` | **V25**（PG 为主，SQLite 兼容占位） | 建议在 062–064 稳定后实施 | 最高；须先过宪章原则 I 评审，并真实跑通双 JVM + PG 16 集成测试 |

> **为什么这样排顺序**：
> 1. `062` 零迁移、零外部依赖，最快验证新增模块（9 → 10）与管理台/CLI 装配链。
> 2. `063` 是企业 Agent 差异化最高频的能力，且能沉淀 `RetrievalPipeline`（后续反哺 027 记忆召回）。
> 3. `064` 打通飞书/企微/钉钉办公入口后，先交付 `sableos-core/channel/` + 飞书跑通参数化契约，再对称补齐企微与钉钉。
> 4. `065` 放在最后，可以一次性把 `062` 自定义人格、`063` 索引重建租约、`064` IM 长连接单活租约纳入同一套集群协调协议，避免返工。

---

## 2. 迁移号与数据边界预留

| 迁移版本 | 归属规格 | 主要表 / 变更 |
| --- | --- | --- |
| **V1–V22** | 已交付（v0.2.0 / 061） | 审计、会话、记忆、沙箱、定时、通知、运行、摘要、审批、委派、团队任务、文件保护、记忆候选、Skill/MCP、Hook、试跑、恢复、临时产物、续派、检查点 |
| **V23** | 063 知识库 | `knowledge_bases`、`knowledge_index_generations`、`knowledge_documents`、`knowledge_chunks`、`knowledge_embeddings`（+ FTS5 / `tsvector`） |
| **V24** | 064 企业 IM 入站 | `inbound_message_dedup` |
| **V25** | 065 多节点部署 | `cluster_nodes`、`cluster_leases`、`schedule_fire_claims`、`cluster_config_versions`、`runs` 扩列（`owner_node_id` / `lease_expires_at` / `cancel_requested_at` / `fencing_token`） |

> 约束：即使某次发布仅包含其中一项，双轨迁移号也必须严格递增且 `sqlite/` 与 `postgresql/` 版本号对齐；严禁跳号或事后改写已发布迁移。

---

## 3. 与 P1 尾项及 Boot 4 迁移的排期建议

1. **并行/前置 P1 尾项**（见 [061 验收报告](./061-single-node-reliability/acceptance-report.md)）：具备真实 DeepSeek / Kimi key 与渠道凭据后，优先闭环 `evals/suite-001@2` 真实基线、036 T015、037 T016 与 016 T005。
2. **Spring Boot 4 迁移窗口**：见 [boot4-migration-checklist.md](./061-single-node-reliability/boot4-migration-checklist.md)。**建议在开工 `063`/`064` 前评估是否先完成 Boot 4 迁移**——否则新引入的 `sableos-knowledge` 与三家 IM 模块在 Boot 3.5 EOL 线上新增依赖，后续仍需再联动升级一次（尤其 `spring-ai-alibaba` 兼容性）。

---

## 4. 宪章 v1.0.1 合规核对表

| 规格 | 涉及宪章条款 | 合规状态与待人工评审项 |
| --- | --- | --- |
| 062 人格库 | I / V / VIII | ✅ 完全合规（新增模块 `sableos-persona`，不改 core 循环、不并入 `sableos-tool`、copy-in 保持单目录独立） |
| 063 知识库 | III / IV / VI / VIII | ✅ 完全合规（契约下沉 `sableos-core/knowledge/`，显式 embedding 映射，禁止混入 Memory） |
| 064 企业 IM | VII / VIII | ✅ 完全合规（契约下沉 `sableos-core/channel/`，三渠道各自独立模块，出站强制过沙箱与 `Redirect.NEVER`） |
| 065 多节点 | I / VIII | ⚠️ **需人工评审**：默认保持单机 SQLite（零外部中间件）；开启 `cluster.enabled=true` 时需共享 PostgreSQL 16+，正式实施前需项目方确认是否同步修订宪章原则 I 的部署口径 |
