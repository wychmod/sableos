# 功能规格 — 知识库（`sableos-knowledge` + `sableos-core/knowledge/`）

**Feature**: `063-knowledge-base`

**Created**: 2026-12-20

**Status**: Implemented

**模块**: `sableos-knowledge`（parent POM 新增模块）+ `sableos-core/knowledge/`（契约依赖倒置）

**Flyway 迁移**: 预留 **V23**（SQLite + PostgreSQL 双轨）

**Input**: [TechnicalSolution.md §10](../../docs/TechnicalSolution.md)、[DemandAnalysis.md](../../docs/DemandAnalysis.md)、[constitution.md 原则 III / IV / VI / VIII](../../.specify/memory/constitution.md)、[ROADMAP-062-065](../ROADMAP-062-065.md)。

---

## 背景与目标

SableOS 已有面向 Agent 个体偏好与历史事实的长期记忆（006 / 027），以及面向会话长文本的上下文预算裁剪（019）。但在企业落地中，Agent 还需要**跨 Agent 共享、可版本化管理、按来源精确定位**的文档语料检索能力（产品手册、SOP、合规制度、FAQ、技术规范）。

本规格交付独立模块 `sableos-knowledge`（契约置于 `sableos-core/knowledge/`），实现本地文档摄取、解析切分、两段式双缓冲索引、关键词 + 语义向量双路召回与 RRF 融合、无向量优雅降级、Agent 显式绑定隔离以及 `retrieve_knowledge` 只读工具接入。

### 架构红线（非协商）

1. **严格依赖倒置（宪章原则 VIII）**：抽象接口（`KnowledgeBackend`、`ChunkStore`、`EmbeddingProvider`、`KnowledgeBindingService`、`RetrievalPipeline`）放在 `sableos-core/knowledge/`；解析器、流水线、存储适配器与 `KnowledgeTools` 放在 `sableos-knowledge`。`sableos-core` 不 import `sableos-knowledge` 类。
2. **与长期记忆（Memory）彻底分离**：知识库是只读共享语料库；Memory（006 / 027）是 Agent 个体记忆。存储表、检索工具（`retrieve_knowledge` vs `recall_memory`）与 Prompt 注入段严禁合并或混用。
3. **显式 Embedding Provider 映射（宪章原则 IV）**：`sableos.embedding.providers` 沿用显式 `name -> provider` 映射，禁用 classpath 类型扫描；未配置时自动降级关键词单路，绝不阻断启动。
4. **写入本体优先与零中断重建**：文档摄取两段式提交（先落文档与文本分块，再异步生成向量并原子切换代号），重建失败或向量服务宕机不得丢失文档、不得让线上检索空窗。
5. **不绕过沙箱与上下文预算**：文件导入校验路径与体积上限；`retrieve_knowledge` 标只读并行（021），大结果走 019 `ToolResultRef`，审计按 048 最小化入参落 `tool_invocations`。

---

## User Scenarios & Testing

### User Story 1 — 知识库管理与两段式双缓冲文档摄取（Priority: P1）

作为知识库管理员，我希望创建知识库并上传/导入文档（Markdown、TXT、HTML、CSV、JSON、PDF），系统自动完成校验、去重、切分和索引构建；重新构建索引期间，线上查询依然读取旧一代有效索引而不中断。

**优先级依据**: 文档摄取与安全可回退的索引生命周期是知识库的基础。

**Independent Test**: 创建 `product-docs` 知识库并导入 3 份文档，验证文档元数据、分块起止偏移和来源定位落库；触发全量重建（含一次模拟向量化失败），验证失败时旧代 `active_generation_id` 不变且查询照常返回，重试成功后原子切换到新代。

**Acceptance Scenarios**:

1. **Given** 已创建知识库 `product-docs`，**When** 上传 `.md` / `.pdf` / `.txt` 文档，**Then** 计算 SHA-256，创建 `STAGING` 代并落盘分块（保留标题路径、chunk 序号、起止行/页），校验通过后原子切换 `active_generation_id`。（FR-001 ~ FR-004）
2. **Given** 同一知识库内已存在相同 SHA-256 文档，**When** 重复上传，**Then** 幂等跳过重复切分与计费向量化，返回 `deduplicated=true` 与既有文档 ID。（FR-003）
3. **Given** 正在重建第 N+1 代索引且中途发生 embedding 失败，**When** 并发发起检索，**Then** 检索持续读取第 N 代完整数据，失败任务记录清晰原因并支持重试，旧代不被破坏。（FR-004、FR-005）

---

### User Story 2 — 双路召回 + RRF 融合与无向量优雅降级（Priority: P1）

作为检索调用方，我希望在配置向量模型时同时利用关键词精确匹配和语义相似度召回并经 RRF 融合排序；在未配置向量模型或向量服务不可用时，仍能自动降级到关键词检索并明确告知已降级。

**优先级依据**: 企业离线/私有部署经常没有向量服务，零外部依赖下必须开箱可用；有向量服务时要能证明融合效果优于单路。

**Independent Test**: 用同一批夹具文档在三组条件下检索：① 仅关键词（无 embedding 配置）、② 离线桩 embedding 双路 + RRF、③ 模拟 embedding 超时/500。验证三组结果格式一致，组 ② 融合命中准确，组 ①/③ 显式标 `degraded=true` 与对应原因码。

**Acceptance Scenarios**:

1. **Given** 已显式配置 `sableos.embedding.*` 且 `ChunkStore` 向量就绪，**When** 查询同义改写问题，**Then** 关键词路与向量路并行召回，按配置权重执行 RRF 融合（`score = Σ w_i / (k + rank_i)`），返回 Top-K 片段、来源路径、行/页范围及各路排名解释。（FR-006、FR-007）
2. **Given** 未配置 `sableos.embedding.*` 或向量请求超时/异常，**When** 发起检索，**Then** 自动降级为关键词单路召回，不抛 500，返回结构与工具输出尾行均包含 `degraded=true` 与原因码（`EMBEDDING_NOT_CONFIGURED` / `EMBEDDING_UNAVAILABLE`）。（FR-008）

---

### User Story 3 — Agent 绑定隔离与 `retrieve_knowledge` 工具闭环（Priority: P2）

作为 Agent 维护者，我希望只给特定 Agent 绑定指定知识库，并在运行中通过 `retrieve_knowledge` 工具按需检索；未绑定知识库的数据对当前 Agent 完全不可见，每次检索都受权限、上下文预算与审计约束。

**优先级依据**: 企业多部门共用一套实例时，部门间知识隔离与引用可溯源是硬性合规需求。

**Independent Test**: 创建 `hr-kb` 与 `eng-kb`，仅给 `eng-agent` 绑定 `eng-kb`。让 `eng-agent` 分别检索 `eng-kb`、显式传 `kbId=hr-kb`、不传 `kbId` 泛查，核对结果零泄漏、`tool_invocations` 落最小化审计、超长片段走 `ToolResultRef`。

**Acceptance Scenarios**:

1. **Given** `eng-agent` 仅绑定 `eng-kb`，**When** 模型调用 `retrieve_knowledge(query, kbId="hr-kb")`，**Then** 直接拒绝并返回 `KNOWLEDGE_BASE_NOT_BOUND`（审计落 `DENIED` 或明确拒绝，零跨库读取）。（FR-009、FR-010）
2. **Given** `retrieve_knowledge` 命中 5 条片段，**When** 返回给模型，**Then** 每条含稳定引用标记 `[kbId:docPath#chunkIndex]`、标题路径与行/页区间；工具属性为 `readOnly=true, sideEffectClass=READ_ONLY`，与其它只读工具可并行调度（021）。（FR-010、FR-011）

---

### User Story 4 — 管理台、CLI 与删除保护（Priority: P3）

作为知识库运维人员，我希望在管理台查看知识库容量、索引代状态、文档列表，执行上传/删除/重建与调试检索，并防止误删仍被 Agent 引用的知识库。

**Independent Test**: 尝试删除已被 `eng-agent` 绑定的知识库，确认默认 `409` 并列出 `boundAgents`；解绑后删除成功，旧索引代按保留策略安全清理。

**Acceptance Scenarios**:

1. **Given** `eng-kb` 正被 `eng-agent` 引用，**When** 请求 `DELETE /api/v1/knowledge-bases/eng-kb`，**Then** 返回 `409`（`KNOWLEDGE_BASE_IN_USE`）并列出引用 Agent 列表。（FR-012、FR-013）

---

### Edge Cases

- **损坏 / 伪装扩展名 / 加密 PDF / 炸弹压缩内容**：上传校验文件大小上限、MIME 与文件魔数；解析失败返回可读 `FAILED` 状态而不写入脏分块。
- **单文档超大**：单文件默认上限 `20 MiB`、单库默认文档上限可配，防 OOM。
- **向量维度漂移**：切换 `embedding` 模型导致维度变更时，必须触发新建 `STAGING` 代全量重算，**禁止**在同一代内混存不同维度向量（启动或写入期 fail-fast 检测维度一致）。
- **无匹配结果 vs 检索失败**：无命中返回空列表（`hits=[]`、`message="未找到相关片段"`），与存储/查询异常明确区分（延续 037 语义）。
- **删除单份文档后**：生成新索引代剔除该文档分块并切换，避免旧引用继续被召回；已引用该文档的历史会话审计不受影响。
- **双轨 SQL 兼容性**：SQLite 默认使用 FTS5 或标准化分词倒排 + 内存/流式余弦相似度；PostgreSQL 支持标准表兜底与可选 `pgvector` 扩展（未安装 `pgvector` 时不阻断迁移与运行）。

---

## Requirements

### Functional Requirements

- **FR-001** 在 `sableos-core/knowledge/` 定义核心契约：`KnowledgeBackend`、`ChunkStore`、`EmbeddingProvider`、`KnowledgeDocument`、`KnowledgeChunk`、`KnowledgeSearchRequest`、`KnowledgeSearchResult`、`KnowledgeBindingService`、`RetrievalPipeline`（可与后续记忆召回复用同一 RRF 实现）。
- **FR-002** 在 `sableos-knowledge` 实现 `LocalKnowledgeBackend`、多格式解析器（`.md` / `.txt` / `.html` / `.csv` / `.json` / `.pdf`）、标题感知切分器、两段式索引流水线与 `KnowledgeTools`。
- **FR-003** 文档摄取校验：大小上限（默认 `20 MiB`）、扩展名白名单、魔数/UTF-8 校验、路径穿越拦截、SHA-256 幂等去重。
- **FR-004** 两段式 + 双缓冲索引：每份知识库维护 `active_generation_id`；摄取/删除/重建先写入 `STAGING` 代（状态 `BUILDING -> READY -> ACTIVE / FAILED / RETIRED`），全部完成并校验后单事务原子切换，旧代仅在无活跃读引用后标记 `RETIRED` 并可按保留策略清理。
- **FR-005** 向量化异步执行：走虚拟线程 + 有界队列 + `Semaphore`（复用 `RuntimeContextSnapshot` 传播上下文，**不注册第二个 `TaskDecorator`**）；失败记录原因支持显式重试，不影响文档元数据与文本分块落库。
- **FR-006** 显式 `sableos.embedding.*` 配置：`name -> provider` 显式映射（支持 `openai` 兼容 `/embeddings`、阿里 DashScope、`mock` 离线桩），记录 `model` 与 `dimension`，禁止混维。
- **FR-007** 双路召回 + RRF 融合：关键词路（SQLite FTS5/BM25 或 PostgreSQL `tsvector` + CJK 分词兜底）与向量路（`ChunkStore` 余弦相似度）并行召回，按 `rrf(k, w_kw, w_vec)` 融合去重后返回 Top-K（默认 `topK=5`，上限 `20`）。
- **FR-008** 优雅降级：未配置 embedding、向量缺失或上游超时/异常时，自动降级至关键词单路并设置 `degraded=true` + `degradeReason`；工具返回文本末尾附清晰降级说明。
- **FR-009** Agent 显式绑定：`AGENT.md` 支持可选 `knowledge_bases: [<kbId>...]`（或后台受控绑定关系，单一真相源在实现计划阶段拍板；**建议**沿用 `kb` 引用表与启动期校验，仅允许绑已存在库）。未绑定库一律不可检索。
- **FR-010** 注册只读工具 `retrieve_knowledge(query, kbId?, topK?)`：声明 `@ToolAttributes(readOnly = true, sideEffectClass = READ_ONLY)`，无涉外副作用，进 `ToolSandboxWiringTest.EXEMPTIONS`（并附理由），输出含稳定引用 `[kbId:docPath#chunkIndex]`。
- **FR-011** 预算与审计：检索结果受 019 上下文预算控制（大片段走 `ToolResultRef`），每次调用落 `tool_invocations` 并按 048 最小化入参（`queryHash` / `kbId` / `topK` / `hitCount` / `degraded`，不默认原样落长敏感正文）。
- **FR-012** 删除保护：知识库仍被任一 Agent 绑定时，默认拒绝删除并返回 `409` + `boundAgents` 清单。
- **FR-013** 提供 REST API（管理面沿用 018 鉴权）、CLI（`sableos kb list/create/import/search/rebuild/delete`）与管理台 `/admin/knowledge`（知识库管理、上传、索引代状态、调试检索，支持中英文、无 `v-html`）。
- **FR-014** 双轨 Flyway **V23** 迁移（SQLite + PostgreSQL），所有表结构只允许经 Flyway 演进，禁止 `ddl-auto` 修改结构。

### Key Entities & Flyway V23 数据模型

| 表名 | 关键字段 | 说明 |
| --- | --- | --- |
| `knowledge_bases` | `id` (PK), `name` (UNIQUE), `description`, `embedding_provider`, `embedding_model`, `embedding_dim`, `chunk_size`, `chunk_overlap`, `active_generation_id`, `status`, `created_at`, `updated_at` | 知识库元数据与当前生效代指针 |
| `knowledge_index_generations` | `id` (PK), `kb_id`, `generation_no`, `status` (`BUILDING`/`READY`/`ACTIVE`/`FAILED`/`RETIRED`), `embedding_dim`, `doc_count`, `chunk_count`, `error_summary`, `created_at`, `activated_at` | 双缓冲代记录；单库至多一条 `ACTIVE`（部分唯一索引兜底） |
| `knowledge_documents` | `id` (PK), `kb_id`, `path`, `title`, `content_type`, `sha256`, `size_bytes`, `status`, `error_summary`, `created_at`, `updated_at` | 原始文档清单与去重键 `(kb_id, sha256)` |
| `knowledge_chunks` | `id` (PK), `kb_id`, `generation_id`, `doc_id`, `doc_path`, `heading_path`, `chunk_index`, `start_line`, `end_line`, `content`, `token_estimate`, `content_sha256` | 按代隔离的文本分块与引用定位 |
| `knowledge_embeddings` | `chunk_id` (PK), `kb_id`, `generation_id`, `embedding_dim`, `vector_blob` (BLOB/BYTEA) | 默认零扩展可插拔向量存储（PostgreSQL 可选 `pgvector` 实现） |

> 注：关键词倒排索引在 SQLite 上走 FTS5 虚表（或 `unicode61` / CJK bigram 辅助列），在 PostgreSQL 上走 `tsvector` + GIN 索引；两种方言在 `sableos-storage` / `sableos-knowledge` 的 V23 各自适配。

### API / CLI / Config 契约概要

**REST API**：

- `GET/POST /api/v1/knowledge-bases`
- `GET/PUT/DELETE /api/v1/knowledge-bases/{kbId}`
- `GET/POST /api/v1/knowledge-bases/{kbId}/documents`（支持 `multipart/form-data` 上传）
- `DELETE /api/v1/knowledge-bases/{kbId}/documents/{docId}`
- `POST /api/v1/knowledge-bases/{kbId}/rebuild` 与 `GET /api/v1/knowledge-bases/{kbId}/generations`
- `POST /api/v1/knowledge-bases/{kbId}/search`（调试检索，返回 `hits[]`、`degraded`、`degradeReason`、`generationId`、`elapsedMs`）

**配置项**（`application.yaml`）：

```yaml
sableos:
  embedding:
    enabled: false
    default-provider: ""
    providers: []   # 显式映射：name / type(openai|dashscope|mock) / base-url / api-key / model / dimension
  knowledge:
    max-file-bytes: 20971520
    default-chunk-size: 800
    default-chunk-overlap: 120
    default-top-k: 5
    max-top-k: 20
    rrf-k: 60
    keyword-weight: 1.0
    vector-weight: 1.0
    index-concurrency: 2
    index-queue-capacity: 64
```

---

## Success Criteria

- **SC-001** 支持 6 类格式导入与 SHA-256 幂等去重；两段式重建中途失败时线上检索 100% 持续读旧代，重试后原子切换新代。（FR-002 ~ FR-005）
- **SC-002** 双路召回 + RRF 在固定离线评测集上的 Recall@5 严格高于单一关键词路；无向量或向量故障时 100% 优雅降级并带显式 `degraded=true` 标记。（FR-006 ~ FR-008）
- **SC-003** Agent 未绑定知识库越权检索 0 条泄漏；`retrieve_knowledge` 审计完整、可与其它只读工具并行、无 019 预算爆窗。（FR-009 ~ FR-011）
- **SC-004** SQLite 与 PostgreSQL 16 均能从 V22 干净升级至 V23 并通过同一组契约测试。（FR-014）
- **SC-005** 引用中删除返回 `409`；管理台与 CLI 端到端通过且无 `v-html`。（FR-012、FR-013）

---

## Assumptions & 跨规格衔接

- 向量检索默认基于库内 BLOB/BYTEA 精确余弦扫描，适合企业私有中小型语料（例如 ≤ 10 万分块）；百万级向量可后续通过 `ChunkStore` SPI 接入 Milvus / Qdrant / `pgvector`。
- 027 记忆召回可后续复用 `sableos-core/knowledge/`（或上移 `retrieval/`）中的 `RetrievalPipeline` 做统一 RRF 融合。
- 034 临时产物清理后续可纳入 `RETIRED` 状态的过期旧索引代回收。
- 在 065 多节点模式下，知识库表在共享 PostgreSQL 中天然一致；`embedding` 重建任务需接入分布式租约避免双节点重复构建。

---

## Harness 与完成门禁

### 验收用例

| 用例 | 优先级与类型 | 需求追溯 | 前置与测试数据 | 执行步骤 | 通过判据 | 实跑状态 |
| --- | --- | --- | --- | --- | --- | --- |
| TC-063-01 · 多格式摄取与幂等去重 | P1 / 边界、异常 | FR-002、FR-003、SC-001 | 准备 `.md`/`.txt`/`.html`/`.csv`/`.json`/`.pdf` 及损坏/超大/穿越夹具 | 导入全部合法样本、重复上传一次、再上传坏样本 | 合法样本均生成带标题/行号分块；重复上传 `deduplicated=true`；坏样本拒绝且零脏分块 | 通过 |
| TC-063-02 · 两段式双缓冲与故障不中断 | P1 / 并发、恢复 | FR-004、FR-005、SC-001 | 已建第 1 代，配置可注入失败的 mock embedding | 触发第 2 代重建并在向量阶段注入异常，同时并发检索；随后恢复重试 | 失败期间检索始终命中完整第 1 代；重试后 `active_generation_id` 原子切至第 2 代且无双 `ACTIVE` | 通过 |
| TC-063-03 · 双路 RRF 与降级标记 | P1 / 算法、降级 | FR-006 ~ FR-008、SC-002 | 含同义表达的 10 篇文档 + 离线可控向量桩 | 跑无向量 / 双路融合 / 向量超时三组查询 | 双路 Recall@5 优于单路；无向量与超时均返回 `degraded=true` 与准确原因码，无 500 | 通过（离线 mock） |
| TC-063-04 · 维度不一致 fail-fast | P1 / 边界 | FR-006 | 已有 dim=4 的库 | 改配 dim=8 后增量写入（不建新代） | 拒绝混维写入并提示需全量重建 | 通过 |
| TC-063-05 · Agent 绑定隔离、并行与审计 | P1 / 安全、审计 | FR-009 ~ FR-012、SC-003、SC-005 | `hr-kb` 与 `eng-kb`，`eng-agent` 仅绑 `eng-kb` | 正常检索、越权指定 `hr-kb`、与 `read_file` 并行调度、删除 `eng-kb` | 越权返回 `KNOWLEDGE_BASE_NOT_BOUND` 零泄漏；并行通过；`tool_invocations` 最小化留痕；删除返回 `409` | 通过 |
| TC-063-06 · 双轨 V23 迁移与管理台 | P2 / 跨库、UI | FR-013、FR-014、SC-004 | 空 SQLite + 空 PostgreSQL 16 + Playwright | V22→V23 迁移与检索 IT；管理台上传/重建/调试检索 | 双库通过同一套断言；前端中英文无错、零 `v-html` | SQLite/UI 通过；PostgreSQL 在未设置环境变量时跳过 |

### 完成检查表

- [x] **H0 开工与依赖** 核对宪章 III/IV/VI/VIII、V22 基线、019/021/027/048 衔接点。
- [x] **H1 设计保真** 核对 `sableos-core/knowledge/` 与 `sableos-knowledge` 分包边界、无混入 Memory。
- [x] **H2 跨功能回归** 回归 `ToolAttributesClassificationTest`、`ToolSandboxWiringTest`、`Memory*Test`、`ArchitectureTest`。
- [x] **H3 依赖核实** 已核验 PDFBox `3.0.8` 的 Apache 2.0 许可证兼容性；依赖 CVE 以 CI 独立 OWASP job 为权威门禁（本地按仓库约定跳过）。
- [x] **H4 全局不变量** 无 `synchronized` 阻塞 IO、不注册第二个 `TaskDecorator`、显式 Provider 映射、审计最小化。
- [x] **H5 实现质量** 本地 11 模块 `mvn -B clean verify` 全绿并已刷新管理台构建产物；PostgreSQL IT 在未设置 `SABLEOS_TEST_POSTGRES_URL` 时按设计跳过，CI OWASP 独立 job 为权威门禁。
- [x] **H6 验收与留证** 补齐 `acceptance-report.md`、`TEST-*.xml` 计数与真实 embedding 联调边界说明。
