# 实施计划 · 知识库（`sableos-knowledge` + `sableos-core/knowledge/`）

**Feature** `063-knowledge-base` · **工作分支** `docs/p2-specs` · **日期** 2026-12-20 · **输入** [规格](spec.md)

## Summary

交付独立模块 `sableos-knowledge`（parent POM 第 11 个模块）与下沉至 `sableos-core/knowledge/` 的契约层，实现企业共享、可版本化、按来源精确定位的只读文档语料库。底层采用双轨 Flyway **V23** 迁移（SQLite FTS5 + PostgreSQL `tsvector`，默认零扩展 BLOB/BYTEA 向量存储并预留 `pgvector` SPI），支持 6 类格式摄取、两段式双缓冲索引切换、关键词 + 语义向量双路召回与 RRF 融合、无向量优雅降级、Agent 显式绑定隔离以及只读并行工具 `retrieve_knowledge`。

- **US1（P1）** 多格式校验、SHA-256 幂等去重、标题感知切分、两段式 `STAGING` 代异步构建与单事务原子切换 `active_generation_id`。
- **US2（P1）** 显式 `sableos.embedding.*` 注册表（禁用类型扫描）、双路召回 + RRF 融合、无向量或上游异常时自动降级并带显式 `degraded=true` + 原因码。
- **US3（P2）** Agent 显式绑定隔离、只读并行工具 `retrieve_knowledge`（接 019 `ToolResultRef` 与 048 最小化审计，进 `ToolSandboxWiringTest.EXEMPTIONS`）。
- **US4（P3）** 删除保护（被引用返回 `409` + `boundAgents`）、REST API、CLI（`sableos kb ...`）与管理台 `/admin/knowledge`（零 `v-html`）。

## Technical Context

| 维度 | 设计 |
| --- | --- |
| 运行时与构建 | JDK 21，Spring Boot 3.5.16（开工前建议评估 Boot 4 迁移窗口，见 [ROADMAP](../ROADMAP-062-065.md) §3），新增第 11 个模块 `sableos-knowledge` |
| 存储与迁移 | 双轨 `V23__knowledge_base.sql`（SQLite FTS5 + PostgreSQL `tsvector`/GIN）；五张表：`knowledge_bases`、`knowledge_index_generations`、`knowledge_documents`、`knowledge_chunks`、`knowledge_embeddings`（BLOB/BYTEA 向量） |
| 依赖核实 | Apache PDFBox（Apache 2.0，开工前在 Maven Central 核验最新版本与无高危 CVE）+ 既有 Jsoup/Jackson/SnakeYAML（按需最小化引入） |
| 异步与并发 | 向量化走虚拟线程 + 有界队列 + `Semaphore`，复用 `RuntimeContextSnapshot` 显式传播上下文（严禁注册第二个 `TaskDecorator`）；阻塞 IO 禁用 `synchronized` |
| 契约与隔离 | 严格依赖倒置：`sableos-core/knowledge/` 定义抽象接口，`sableos-knowledge` 实现；与 Memory（006/027）的表、工具和 Prompt 段彻底分离 |
| 预算与审计 | `retrieve_knowledge` 标 `@ToolAttributes(readOnly = true, sideEffectClass = READ_ONLY)`；大片段走 019 `ToolResultRef`；`tool_invocations` 按 048 仅落最小化入参摘要 |
| 前端与测试 | `KnowledgePage.vue` + `api/knowledge.ts` + `en.ts`；JUnit 5 + SQLite & PostgreSQL 16 双库 IT + MockMvc；沿用 Spotless / Checkstyle / P3C / SpotBugs / CI OWASP |

## Constitution Check

| 原则 | Phase 0 门槛 | Phase 1 复核 |
| --- | --- | --- |
| I | 同一 JDK 21 / Boot 3 单体 | 零强制外部中间件；SQLite 默认档开箱可用，向量服务可选 |
| II | 保留自实现 ReAct | `retrieve_knowledge` 作为标准 `SableTool` 由 `ReActLoop` + `ToolExecutor` 调度 |
| III | 禁用 Spring AI 自动工具执行 | 仅经 `ToolRegistry` 注册并由 `ToolExecutor` 执行 |
| IV | 显式 Provider 映射 | `sableos.embedding.providers` 采用显式 `name -> provider` 映射，禁止 classpath 类型扫描 |
| V | Tool 保持单模块 | 知识库独立模块 `sableos-knowledge`，不把解析/向量化塞进 `sableos-tool` |
| VI | 审计继续落库 | 检索调用全量落 `tool_invocations`（048 最小化入参），结构只走 Flyway V23 |
| VII | 沿用 Sandbox | 文件导入校验路径/魔数/大小；只读工具无涉外副作用，显式登记 `ToolSandboxWiringTest.EXEMPTIONS` 并写理由 |
| VIII | 依赖倒置与模块边界 | `sableos-core/knowledge/` 无反向依赖 `sableos-knowledge`；与 Memory 严格分离 |
| IX | US1–US4 各可独立验收 | `TC-063-01`..`TC-063-06` 覆盖摄取去重、双缓冲不中断、RRF/降级、混维 fail-fast、绑定隔离、V23 双库与管理台 |

前后两次核对无宪章例外。

## Project Structure

### 规格产物

```text
specs/063-knowledge-base/
├── spec.md
├── plan.md
└── tasks.md
```

### 实施落点

| 模块与路径 | 计划 |
| --- | --- |
| `pom.xml` | 登记第 11 模块 `sableos-knowledge` 及核验后的 PDFBox 等受管版本 |
| `sableos-core/src/main/java/com/sableos/core/knowledge/` | 新增 DIP 契约与核心类型：`KnowledgeBackend`、`ChunkStore`、`EmbeddingProvider`、`KnowledgeBindingService`、`RetrievalPipeline`（统一 RRF 实现）、`KnowledgeDocument`、`KnowledgeChunk`、`KnowledgeSearchRequest`、`KnowledgeSearchResult`、`KnowledgeException` |
| `sableos-core/src/main/java/com/sableos/core/agent/` / `profile/` | `Profile` / `AgentDefinitionFile` 支持可选 `knowledge_bases: [<kbId>...]` 读取与启动期存在性校验（单一真相源） |
| `sableos-storage/src/main/resources/db/migration/{sqlite,postgresql}/V23__knowledge_base.sql` | 双轨 V23 五表、部分唯一索引（单库至多一条 `ACTIVE` 代）、SQLite FTS5 / PG `tsvector` + GIN |
| `sableos-storage/src/main/java/com/sableos/storage/knowledge/` | 新增 JPA 实体、Repository、`JdbcKnowledgeChunkStore`（SQLite/PG 方言适配、可选 `pgvector` 扩展点）、原子切代事务 |
| `sableos-knowledge/pom.xml` | 依赖 `sableos-core`、`sableos-storage`（仅适配器）、PDFBox 等；零反向污染 core |
| `sableos-knowledge/src/main/java/com/sableos/knowledge/` | 新增 `LocalKnowledgeBackend`、`parser/`（`.md`/`.txt`/`.html`/`.csv`/`.json`/`.pdf` 解析器）、`MarkdownAwareChunker`、`TwoStageIndexPipeline`、`EmbeddingProviderRegistry`（`openai`/`dashscope`/`mock`）、`KnowledgeTools`（`retrieve_knowledge`） |
| `sableos-boot/src/main/java/com/sableos/boot/knowledge/` | 新增 `EmbeddingProperties`、`KnowledgeProperties`、`KnowledgeConfiguration`；`application.yaml` 增加 `sableos.embedding.*` 与 `sableos.knowledge.*` |
| `sableos-web/src/main/java/com/sableos/web/api/KnowledgeApiController.java` | 交付知识库 CRUD、文档上传/删除、rebuild、generations、debug search REST API（018 鉴权 + 5 字段信封） |
| `sableos-cli/src/main/java/com/sableos/cli/SableOsCli.java`、`command/KbCommand.java`、`SableOsRuntime.java` | 注册 `sableos kb list/create/import/search/rebuild/delete` 并在 `SableOsRuntime` 接线 |
| `sableos-web/src/main/frontend/src/` | 新增 `api/knowledge.ts`、`pages/KnowledgePage.vue`，更新 `router/`、`i18n/messages/en.ts`；构建刷新 `static/admin/**` |
| `sableos-boot/src/test/java/com/sableos/boot/knowledge/` | 新增 `KnowledgeIT.java`（SQLite）与 `KnowledgePostgresIT.java`（PG 16 V23） |

### 依赖与顺序

1. **H0**：评估是否先执行 Boot 4 迁移；核验 PDFBox 版本与 CVE；核对 V22 基线、019/021/027/048 衔接点。
2. **US1**：先定 `sableos-core/knowledge/` 契约与双轨 V23 迁移，再交付 `sableos-storage/knowledge/`、6 类解析器、`MarkdownAwareChunker`、`TwoStageIndexPipeline` 与双缓冲切代。
3. **US2**：交付 `EmbeddingProviderRegistry`、`RetrievalPipeline`（RRF）与优雅降级（`EMBEDDING_NOT_CONFIGURED` / `EMBEDDING_UNAVAILABLE`）及维度一致性 fail-fast。
4. **US3**：交付 Agent `knowledge_bases` 绑定校验、`KnowledgeTools`（`retrieve_knowledge`）、并行调度属性、019 `ToolResultRef` 与 048 最小化审计及豁免表登记。
5. **US4**：交付删除保护（`409 KNOWLEDGE_BASE_IN_USE`）、REST、CLI `kb` 与管理台 `/admin/knowledge` 并构建入库。
6. **验证**：实跑 `TC-063-01`..`TC-063-06`（含真实 PostgreSQL 16 V23）、回归测试与 `mvn -B clean verify`。

## Complexity Tracking

无需宪章例外。双缓冲索引代表虽增加一层指针切换，但这是满足「向量化失败不丢文档、线上零空窗」的最小可靠模型；BLOB/BYTEA 默认余弦扫描保持零外部向量库依赖，未来百万级语料可通过既有 `ChunkStore` SPI 外接。
