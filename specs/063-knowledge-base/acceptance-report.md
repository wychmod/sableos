# 063 知识库验收报告

> 2026-12-22。分支 `feat/063-knowledge-base`，基线提交 `0df43cf`；Stage 2 变更仍在工作树，未执行 commit / push。最终 reactor 为 **11 个 Maven 模块**，Flyway 最高版本为 **V23**。本轮未修改 `.github/workflows/**`，未使用或记录任何真实 API key、token 或 secret。

## 1. 交付结果

| 范围 | 结果 |
| --- | --- |
| REST API | `KnowledgeApiController` 提供 `/api/v1/knowledge-bases` 的列表、创建、详情、更新、删除，以及文档列表、multipart 上传、文档删除、`rebuild`、`generations` 与调试检索。沿用 018 鉴权、5 字段响应信封和稳定原因码；被 Agent 引用删除返回 `409 KNOWLEDGE_BASE_IN_USE` 与 `boundAgents`。 |
| CLI | `sableos kb list/create/import/search/rebuild/delete` 已接入 `SableOsCli`；成功退出 `0`，参数、导入、索引、未知 ID、引用保护与未确认删除均返回非零。 |
| 管理台 | `/admin/knowledge` 已接入路由与中英文文案，支持容量、文档/索引代状态、上传、重建、调试检索和引用阻止删除提示。`static/admin/**` 已由 `npm run build` 刷新。 |
| Agent 工具 | `retrieve_knowledge` 只检索当前 Agent 显式绑定的知识库，返回 `[kbId:docPath#chunkIndex]` 稳定引用；只读并行、越权零泄漏、最小化审计与降级标记均有单测/IT 覆盖。 |
| 文档 | `README.md`、`docs/sableos.md`、`website/index.html` 与 `docs/images/architecture.svg` 已更新为 11 模块、V23、知识库混合召回、原子重建、CLI/REST/管理台/工具能力；飞书、企微、钉钉入站与多节点仍标为规划中。 |

## 2. 验证命令与结果

| 命令 | 结果 |
| --- | --- |
| `mvn -B spotless:apply && mvn -B clean verify` | **BUILD SUCCESS**，11 模块全部通过 Spotless、Checkstyle、PMD/P3C、SpotBugs + FindSecurityBugs、Surefire、Failsafe 与 ArchUnit。OWASP Dependency-Check 按仓库本地约定默认跳过，CI 独立 job 仍是权威门禁。 |
| `npm test && npm run build` | 成功；Node 回归 **38/38** 通过，`vue-tsc --noEmit` 与 Vite 生产构建通过（**156 modules**），`static/admin/**` 已刷新。 |
| `v-html` 模板指令扫描 | `sableos-web/src/main/frontend/src/` 中 `v-html\s*=` 命中 **0**；仅源码注释提到“不使用 `v-html`”。 |
| SVG / Markdown 健全性 | `docs/images/architecture.svg` XML 解析通过；`README.md`、`docs/sableos.md`、`tasks.md`、`spec.md`、本报告的 markdownlint 通过。 |
| 官网健全性 | 按 `pages.yml` 同口径校验：`website/index.html` 引用的 10 个本地资源全部存在，外部 CDN 命中 **0**；中英文文案均覆盖知识库能力。 |

## 3. 精确测试计数

口径：读取最终 `mvn -B clean verify` 生成的各模块 `target/surefire-reports/TEST-*.xml` 与 `target/failsafe-reports/TEST-*.xml` 根节点属性并逐项求和，不汇总 `.txt`。

### Surefire

| 模块 | XML 文件数 | tests | failures | errors | skipped |
| --- | ---: | ---: | ---: | ---: | ---: |
| `sableos-boot` | 38 | 126 | 0 | 0 | 2 |
| `sableos-channel-cli` | 8 | 57 | 0 | 0 | 0 |
| `sableos-cli` | 15 | 98 | 0 | 0 | 0 |
| `sableos-core` | 131 | 1013 | 0 | 0 | 0 |
| `sableos-knowledge` | 3 | 11 | 0 | 0 | 0 |
| `sableos-memory` | 13 | 83 | 0 | 0 | 0 |
| `sableos-persona` | 6 | 98 | 0 | 0 | 0 |
| `sableos-provider` | 12 | 70 | 0 | 0 | 0 |
| `sableos-storage` | 36 | 196 | 0 | 0 | 0 |
| `sableos-tool` | 45 | 423 | 0 | 0 | 0 |
| `sableos-web` | 36 | 305 | 0 | 0 | 0 |
| **合计** | **343** | **2480** | **0** | **0** | **2** |

### Failsafe

| 模块 | XML 文件数 | tests | failures | errors | skipped |
| --- | ---: | ---: | ---: | ---: | ---: |
| `sableos-boot` | 5 | 15 | 0 | 0 | 1 |
| **合计** | **5** | **15** | **0** | **0** | **1** |

按上述 XML 口径，Surefire + Failsafe 共 **2495** 项、**0 failures**、**0 errors**、**3 skipped**。跳过项均来自未设置 `SABLEOS_TEST_POSTGRES_URL`：`KnowledgePostgresIT` 同时出现在 boot surefire 与 failsafe，故两个套件各记录一次；`ArtifactRetentionPostgresIT` 在 surefire 中记录一次。

关键回归均通过：`ArchitectureTest` 4 项、`ToolAttributesClassificationTest` 4 项、`ToolSandboxWiringTest` 2 项，全部 `Memory*Test` 通过。本批新增主要用例为 `KnowledgeApiControllerTest` 6 项、`KbCommandTest` 10 项、知识库模块单测 11 项、`KnowledgeIT` 2 项。

## 4. Fat-JAR CLI Smoke

在最终 `mvn -B clean verify` 产出的 `sableos-boot/target/sableos-boot-0.2.0.jar` 上复跑，使用 `mktemp -d` 隔离工作区，显式配置进程内 `mock` embedding，导入文件位于 `<tmp>/ws/knowledge/imports/`。所有命令按预期退出；结束后临时目录已清理。

| 场景 | 退出码 | 预期 |
| --- | ---: | --- |
| `kb list` | 0 | 空列表成功。 |
| `kb create --id kb_smoke --name smoke-kb --embedding-provider local-mock ...` | 0 | 创建成功。 |
| 再次 `kb create --name smoke-kb` | 1 | 名称冲突。 |
| `kb import kb_smoke <tmp>/ws/knowledge/imports/runbook.md` | 0 | 摄取并等待 ACTIVE。 |
| `kb import kb_smoke <tmp>/outside.md` | 1 | 拒绝导入根目录外文件。 |
| `kb import kb_smoke <tmp>/ws/knowledge/imports/missing.md` | 1 | 缺失文件失败。 |
| `kb search kb_smoke "restart the service" --top-k 3` | 0 | 检索成功。 |
| `kb search kb_missing "anything"` | 1 | 未知知识库失败。 |
| `kb rebuild kb_smoke` | 0 | 新代构建并原子切换成功。 |
| `kb rebuild kb_missing` | 1 | 未知知识库失败。 |
| `kb delete kb_smoke` | 1 | 缺少 `--yes` 确认。 |
| `kb delete kb_smoke --yes` | 0 | 删除成功。 |
| `kb delete kb_missing --yes` | 1 | 未知知识库失败。 |

`SMOKE_RESULT=PASS`，成功与失败路径均同时得到验证。

## 5. PostgreSQL IT 状态

`KnowledgePostgresIT` 使用与 `ArtifactRetentionPostgresIT` 完全一致的 gating：

```java
@EnabledIfEnvironmentVariable(named = "SABLEOS_TEST_POSTGRES_URL", matches = ".+")
```

本轮环境未设置 `SABLEOS_TEST_POSTGRES_URL`，因此报告中的跳过消息为 `Environment variable [SABLEOS_TEST_POSTGRES_URL] does not exist`。SQLite 的 `KnowledgeIT` 已真实执行 2 项并通过；真实 PostgreSQL 16 的 V22→V23 与双库检索契约测试需要在验收环境注入该环境变量后执行。

CI 的 PostgreSQL service 只有一个库。`KnowledgePostgresIT` 使用独立库 `sableos_kb_it`，避免先启动时把 008 白名单播种标记写入共享库，导致随后执行的 `ArtifactRetentionPostgresIT` 忽略自己的 `file.allowed-paths`。

## 6. TC-063 验收

| 用例 | 结果 | 证据 |
| --- | --- | --- |
| TC-063-01 · 多格式摄取与幂等去重 | 通过 | `KnowledgeIngestionTest`、`KnowledgeToolsTest` 与 fat JAR 导入 smoke。 |
| TC-063-02 · 两段式双缓冲与故障不中断 | 通过 | `KnowledgeIT.concurrentRetrievalDuringIndexingAndAtomicRetry`：重建阻塞时 8 路并发检索持续读旧 ACTIVE，注入失败后旧代不变，重试后原子切代且仅一条 ACTIVE。 |
| TC-063-03 · 双路 RRF 与降级标记 | 通过（离线 mock） | `KnowledgeRetrievalEvalTest` 固定同义文档夹具，验证 RRF 优于关键词单路及无向量/故障降级。 |
| TC-063-04 · 维度不一致 fail-fast | 通过 | 知识库模块混维写入单测先于落库拒绝。 |
| TC-063-05 · Agent 绑定隔离、并行与审计 | 通过 | `KnowledgeIT` 覆盖越权零泄漏、只读并行、最小化审计与 `409` 删除保护；`KnowledgeApiControllerTest` 覆盖 API 映射。 |
| TC-063-06 · 双轨 V23 迁移与管理台 | SQLite/UI 通过；PostgreSQL 条件跳过 | SQLite 与 V23 已由 IT/全量测试覆盖；管理台由 38 项前端逻辑测试、类型检查、生产构建与零 `v-html` 扫描覆盖；PostgreSQL 未注入环境变量，按设计跳过。 |

## 7. 本轮收口修复

| 问题 | 修复 |
| --- | --- |
| `KnowledgeTools.backend` 的 SpotBugs `EI_EXPOSE_REP2` | 按仓库既有做法加方法级 `@SuppressFBWarnings`，说明共享协作者只调用、不暴露，并写明撤销条件。 |
| 异步重建在事务外调用 `@Modifying` 删除向量 | 为 `JdbcKnowledgeChunkStore.deleteEmbeddingsForGeneration` 增加 `@Transactional(rollbackFor = Exception.class)`；原问题会令首次构建直接 `FAILED`。 |
| IT 覆盖 registry 仍会实例化正式 Bean | 两个 IT 在 `@DynamicPropertySource` 中同时登记 mock provider 定义，保留显式 name 映射，不做类型扫描。 |
| 可控桩未命中真实向量线程名 | 将识别条件改为 `knowledge-embed-`，使并发 IT 真正在向量化阶段阻塞。 |

## 8. 已知边界

- **外部 embedding**：本批验收使用进程内确定性 `mock` embedding，证明摄取、向量化、混合召回、降级和重建协议；没有调用真实 OpenAI / DashScope embedding API，也没有验证外部服务的延迟、限流、费用或供应商侧模型差异。启用真实 provider 时沿用相同 `/embeddings` 协议，但仍需在有凭据的环境中单独留证。
- **PostgreSQL**：当前环境没有 PostgreSQL 16 实例，相关 IT 按环境变量条件跳过；SQLite 与双轨迁移文件已在本地全绿。
- **浏览器自动化**：本轮按用户要求重跑了前端 Node 测试、类型检查、Vite 构建和零 `v-html` 扫描，未重复运行 Playwright/Chrome 交互式走查。
- **依赖 CVE**：本地 OWASP Dependency-Check 按仓库约定跳过；CI 独立 job 仍是权威门禁。新引入的 PDFBox 版本为 `3.0.8`。
- **范围**：飞书、企微、钉钉入站，多租户、SSO、完整 RBAC 与多节点协作仍未交付。
