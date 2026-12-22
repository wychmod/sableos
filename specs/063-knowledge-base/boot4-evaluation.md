# 063 开工评估：Spring Boot 4 与 PDFBox

**Date**: 2026-12-22

## 1. Spring Boot 4 结论

**决策：本 feature 保持 JDK 21 + Spring Boot 3.5.16，不把 Boot 4 迁移夹带进知识库交付。**

- 宪章原则 I 当前锁定“JDK 21 + Spring Boot 3.x 单体应用”。升级到 Boot 4 属于框架主版本变更，必须先修订宪章并由独立 Spec-Kit feature 承接，不能在 063 的业务任务中顺手升级。
- 迁移会联动 Spring AI 1.1.x → 2.x、springdoc 2.8.x → 3.x、Hibernate / Jackson / JUnit 等依赖，并要求重新验证 V1–V22（本轮新增 V23）双轨迁移、管理台构建与四层质量门禁。
- 现有 `specs/061-single-node-reliability/boot4-migration-checklist.md` 已登记完整迁移矩阵、CVE 抑制撤销条件与回归门禁；063 只消费该结论，不重复建立第二份迁移清单。
- 因此本 feature 的编译、测试与运行基线固定为 JDK 21 + Boot 3.5.16；知识库模块不得引入仅在 Boot 4 / Spring AI 2.x 可用的 API。

## 2. PDFBox 依赖核验

**决策：使用 `org.apache.pdfbox:pdfbox:3.0.8`。**

- 坐标：`org.apache.pdfbox:pdfbox:3.0.8`，父 POM `<dependencyManagement>` 统一锁版本，`sableos-knowledge` 只声明 artifactId。
- 许可：Apache License 2.0，与仓库 `LICENSE` 兼容。
- 运行基线：PDFBox 3.x 使用 `Loader` API，面向 JDK 21 运行环境；本次 `mvn test-compile` 已实际解析并编译通过。
- CVE 门禁：本地 OWASP Dependency-Check 首跑受 NVD 网络条件限制（见 `AGENTS.md` §5.3），CI 独立 dependency-check job 仍是权威门禁；若该版本命中 CVSS ≥ 8 漏洞，必须升级或按既有规范登记带理由的抑制，不能裸放行。

## 3. 衔接点核对

- **019 `ToolResultRef`**：`retrieve_knowledge` 返回完整结果，不自行复制裁剪逻辑；PromptBuilder 在上下文预算超限时统一登记引用并保留可回查原文。
- **021 只读并行**：工具声明 `readOnly=true`、`parallelizable=true`、`sideEffectClass=READ_ONLY`，可进入只读并行批次。
- **027 Memory 边界**：知识库使用独立五表与 `retrieve_knowledge`，不复用 Memory 表、MemoryTools 或 Prompt 记忆段。
- **048 最小化审计**：入参只保留 `kbId` / `topK` / `queryHash`，不落原始查询；结果首行固定携带 `hitCount` / `degraded`，随 `tool_invocations.result_json` 留痕。
- **迁移基线**：本轮新增 V23，上一基线为 V22（`run_checkpoints`）；SQLite 与 PostgreSQL 双轨同时交付。
