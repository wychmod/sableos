# Tasks — 知识库（063-knowledge-base）

**Status**: Stage 1 / Stage 2 已完成（T001–T026）

> **入口与口径**：按 [plan.md](./plan.md) 与 [spec.md](./spec.md) 拆解；开工前请确认 Boot 4 迁移排期决策。完成后测试总数以 `target/{surefire,failsafe}-reports/TEST-*.xml` 的 `tests` 属性汇总。

## 1. 开工与依赖（H0）

- [x] T001 核对宪章 III/IV/VI/VIII、V22 迁移基线及 019（`ToolResultRef`）、021（只读并行）、027（与 Memory 边界）、048（最小化审计）衔接点，并完成 Boot 4 迁移前置评估结论登记。
- [x] T002 在 Maven Central 核验 PDF 解析依赖（Apache PDFBox）最新版本、JDK 21 兼容性、Apache 2.0 许可证与 CVE 状态，在 `pom.xml` 登记第 11 个模块 `sableos-knowledge` 与受管版本。
  - **预期落点**：`pom.xml`、`sableos-knowledge/pom.xml`。

## 2. US1 — 知识库管理与两段式双缓冲文档摄取（P1，FR-001 ~ FR-005、FR-014）

- [x] T003 [US1] 在 `sableos-core/knowledge/` 定义 DIP 契约与领域值对象：`KnowledgeBackend`、`ChunkStore`、`EmbeddingProvider`、`KnowledgeBindingService`、`RetrievalPipeline`、`KnowledgeDocument`、`KnowledgeChunk`、`KnowledgeSearchRequest`、`KnowledgeSearchResult`、`KnowledgeException`（严禁引用 `sableos-knowledge`）。
  - **预期落点**：`sableos-core/src/main/java/com/sableos/core/knowledge/`。
- [x] T004 [US1] 编写双轨 Flyway **V23** 迁移（五表、`(kb_id, sha256)` 唯一索引、单库至多一条 `ACTIVE` 的部分唯一索引、SQLite FTS5 / PostgreSQL `tsvector` + GIN）。
  - **预期落点**：`sableos-storage/src/main/resources/db/migration/{sqlite,postgresql}/V23__knowledge_base.sql`。
- [x] T005 [US1] 实现 `sableos-storage/knowledge/` 实体、仓储与 `ChunkStore` 双库方言适配器（含 BLOB/BYTEA 向量存取、单事务原子切代 `activateGeneration` 与可选 `pgvector` SPI 钩子）。
  - **预期落点**：`sableos-storage/src/main/java/com/sableos/storage/knowledge/`。
- [x] T006 [US1] 实现 6 类格式解析器（`.md` / `.txt` / `.html` / `.csv` / `.json` / `.pdf`）与安全校验（20 MiB 上限、扩展名白名单、魔数/UTF-8、防路径穿越、防加密 PDF/炸弹内容）。
  - **预期落点**：`sableos-knowledge/src/main/java/com/sableos/knowledge/parser/`。
- [x] T007 [US1] 实现 `MarkdownAwareChunker`（保留标题路径、chunk 序号、起止行/页偏移、可配 `chunkSize`/`chunkOverlap`）。
  - **预期落点**：`sableos-knowledge/src/main/java/com/sableos/knowledge/MarkdownAwareChunker.java`。
- [x] T008 [US1] 实现 `TwoStageIndexPipeline` 与 `LocalKnowledgeBackend`：SHA-256 幂等去重、先落 `STAGING` 代文本分块、虚拟线程 + 有界队列 + `Semaphore` 异步向量化（复用 `RuntimeContextSnapshot`，不注册第二个 `TaskDecorator`）、全校验通过后原子切代、失败可重试且旧代零空窗。
  - **预期落点**：`sableos-knowledge/src/main/java/com/sableos/knowledge/`。

## 3. US2 — 双路召回 + RRF 融合与无向量优雅降级（P1，FR-006 ~ FR-008）

- [x] T009 [US2] 实现显式 `EmbeddingProviderRegistry`（`openai` 兼容 `/embeddings`、阿里 `dashscope`、`mock` 离线桩），禁止类型扫描，记录 `model` 与 `dimension`。
  - **预期落点**：`sableos-knowledge/src/main/java/com/sableos/knowledge/EmbeddingProviderRegistry.java`。
- [x] T010 [US2] 实现维度一致性 fail-fast 检查：同代禁止混存不同维度向量，检测到变更提示新建 `STAGING` 代全量重建。
  - **预期落点**：`sableos-knowledge/src/main/java/com/sableos/knowledge/TwoStageIndexPipeline.java`。
- [x] T011 [US2] 实现 `RetrievalPipeline`（关键词路 + 向量余弦路并行召回、RRF 融合 `score = Σ w_i / (k + rank_i)`、去重与排名解释、Top-K 默认 5 上限 20）及优雅降级（`EMBEDDING_NOT_CONFIGURED` / `EMBEDDING_UNAVAILABLE`，显式 `degraded=true`）。
  - **预期落点**：`sableos-core/src/main/java/com/sableos/core/knowledge/RetrievalPipeline.java`、`sableos-knowledge/src/main/java/com/sableos/knowledge/LocalKnowledgeBackend.java`。
- [x] T012 [US2] 补齐 boot 配置与装配：`EmbeddingProperties`、`KnowledgeProperties`、`KnowledgeConfiguration` 与 `application.yaml` 的 `sableos.embedding.*` / `sableos.knowledge.*` 默认段。
  - **预期落点**：`sableos-boot/src/main/java/com/sableos/boot/knowledge/`、`sableos-boot/src/main/resources/application.yaml`。

## 4. US3 — Agent 绑定隔离与 `retrieve_knowledge` 工具闭环（P2，FR-009 ~ FR-011）

- [x] T013 [US3] 扩展 `AgentDefinitionFile` / `Profile` 支持可选 `knowledge_bases: [<kbId>...]` 与启动期存在性校验，实现 `KnowledgeBindingService`。
  - **预期落点**：`sableos-core/src/main/java/com/sableos/core/agent/`、`sableos-core/src/main/java/com/sableos/core/profile/`、`sableos-knowledge/`。
- [x] T014 [US3] 实现 `KnowledgeTools`（`retrieve_knowledge(query, kbId?, topK?)`）：标 `@ToolAttributes(readOnly = true, sideEffectClass = READ_ONLY)`，输出稳定引用 `[kbId:docPath#chunkIndex]` 与降级尾行，越权返回 `KNOWLEDGE_BASE_NOT_BOUND`；登记 `ToolSandboxWiringTest.EXEMPTIONS` 并附理由。
  - **预期落点**：`sableos-knowledge/src/main/java/com/sableos/knowledge/KnowledgeTools.java`、`ToolSandboxWiringTest`。
- [x] T015 [US3] 接入 019 `ToolResultRef`（大片段预算裁剪）与 048 最小化审计（`queryHash` / `kbId` / `topK` / `hitCount` / `degraded` 落 `tool_invocations`，不原样落敏感长文本）。
  - **预期落点**：`sableos-knowledge/src/main/java/com/sableos/knowledge/KnowledgeTools.java`、`sableos-core/src/main/java/com/sableos/core/knowledge/`。
- [x] T016 [US3] 编写 `KnowledgeToolsTest` 与并行调度单测：验证只读并行（021）、越权零泄漏、空命中与异常语义区分、最小化审计。
  - **预期落点**：`sableos-knowledge/src/test/java/com/sableos/knowledge/`。

## 5. US4 — 管理台、CLI 与删除保护（P3，FR-012 / FR-013）

- [x] T017 [US4] 实现 `KnowledgeApiController`（CRUD、multipart 上传、删文档、rebuild、generations、debug search）与删除保护（被 Agent 引用返回 `409 KNOWLEDGE_BASE_IN_USE` + `boundAgents`），复用 018 鉴权与 5 字段信封。
  - **预期落点**：`sableos-web/src/main/java/com/sableos/web/api/KnowledgeApiController.java`。
- [x] T018 [US4] 实现 CLI `KbCommand`（`list`/`create`/`import`/`search`/`rebuild`/`delete`）并在 `SableOsCli` 与 `SableOsRuntime` 接线。
  - **预期落点**：`sableos-cli/src/main/java/com/sableos/cli/command/KbCommand.java`、`SableOsCli.java`、`SableOsRuntime.java`。
- [x] T019 [US4] 实现管理台 `/admin/knowledge`：`api/knowledge.ts` 与 `pages/KnowledgePage.vue`（容量、索引代状态、上传、重建、调试检索、引用阻止删除提示，零 `v-html`）。
  - **预期落点**：`sableos-web/src/main/frontend/src/api/knowledge.ts`、`pages/KnowledgePage.vue`、`router/`。
- [x] T020 [US4] 补齐中英文文案（`i18n/messages/en.ts`）并手工执行 `npm ci && npm run build` 刷新 `static/admin/**`。
  - **预期落点**：`sableos-web/src/main/frontend/src/i18n/messages/en.ts`、`sableos-web/src/main/resources/static/admin/**`。

## 6. 验收与 Harness 门禁（TC-063-01 ~ TC-063-06，H1 ~ H6）

- [x] T021 编写并实跑单测与离线评测夹具：覆盖 `TC-063-01`（6 类格式 + 去重 + 坏样本）、`TC-063-03`（10 篇同义文档 Recall@5 对比 + 无向量/超时降级）、`TC-063-04`（混维 fail-fast）。
  - **预期落点**：`sableos-knowledge/src/test/java/com/sableos/knowledge/`。
- [x] T022 编写并实跑 `KnowledgeIT`（SQLite）：覆盖 `TC-063-02`（并发检索 + 故障不中断 + 重试切代无双 `ACTIVE`）与 `TC-063-05`（绑定隔离、并行、审计、409 删除保护）。
  - **预期落点**：`sableos-boot/src/test/java/com/sableos/boot/knowledge/KnowledgeIT.java`。
- [x] T023 编写 `KnowledgePostgresIT`（真实 PostgreSQL 16）：覆盖 `TC-063-06` 双库 V22→V23 迁移与检索契约一致性断言；本轮未设置 `SABLEOS_TEST_POSTGRES_URL`，与 `ArtifactRetentionPostgresIT` 一致按设计跳过，需在 CI/带库环境执行。
  - **预期落点**：`sableos-boot/src/test/java/com/sableos/boot/knowledge/KnowledgePostgresIT.java`。
- [x] T024 验证 `/admin/knowledge`（前端 38 项 Node 测试、类型检查、生产构建、EN-ZH 文案与零 `v-html` 扫描）与 CLI `sableos kb` Fat-JAR 成功/失败路径回归；本轮未重复运行 Playwright/Chrome 交互式走查。
- [x] T025 跨功能回归与全局门禁：实跑 `ToolAttributesClassificationTest`、`ToolSandboxWiringTest`、`Memory*Test`、`ArchitectureTest` 与 11 模块 `mvn -B clean verify`；OWASP Dependency-Check 本地按仓库约定跳过，以 CI 独立 job 为权威门禁。
- [x] T026 验收留证：产出 `specs/063-knowledge-base/acceptance-report.md`，记录 `TEST-*.xml` 精确测试数与真实 embedding 联调边界说明。
