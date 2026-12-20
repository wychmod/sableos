# Spring Boot 4 迁移与依赖抑制撤销清单（061）

> 本清单仅作迁移评估与治理台账，不修改 `.specify/memory/constitution.md`（宪章原则 I 当前锁定 JDK 21 + Spring Boot 3.x）。

## 1. 为何本轮暂缓升级 Spring Boot 4

- 仓库宪章原则 I 明确约束为 **JDK 21 + Spring Boot 3.x 单体应用**；升级 Boot 4 涉及框架大版本与配套生态联动，须先走宪章修订与独立 Spec-Kit feature（按 `AGENTS.md` §10 约定，不在业务/稳定性 task 中顺手升级）。
- `spring-boot-starter-parent` 3.5.16 为 3.5 OSS 线终版（2026-06-30 EOL），Spring Framework 6.2.19 与 Spring AI 1.1.8 在 OSS 线均无进一步修复版。

## 2. OWASP Dependency-Check 抑制条目与撤销条件

权威源文件：`config/dependency-check-suppressions.xml`（4 条 `<suppress>`，无裸抑制）。

| # | 命中标识 (`packageUrl` / `sha1`) | CVE 列表 | 当前缓解 / 不可达依据 | 撤销条件 |
| --- | --- | --- | --- | --- |
| 1 | `^pkg:maven/org\.springframework/spring-.*@6\.2\.19$` | `CVE-2026-47884`、`CVE-2026-47890`、`CVE-2026-47891`、`CVE-2026-47892`、`CVE-2026-59283`、`CVE-2026-59313` | 6.2.x OSS 线终版无修复（修复在商业版 6.2.20 或 Boot 4 的 Spring Framework 7.0.9）；默认仅监听 `127.0.0.1` | 迁移至 Spring Boot 4 / Spring Framework `>= 7.0.9` 后删除本条，跑 CI OWASP 确认无残留 |
| 2 | `^pkg:maven/org\.springframework\.ai/spring-ai-.*@1\.1\.8$` | `CVE-2026-59318` | 1.1.x OSS 线终版无修复（修复在 Spring AI 2.x，需 Boot 4）；SableOS 按宪章原则 III 禁用 Spring AI 自动 tool 执行（`internalToolExecutionEnabled(false)`，回归测试钉死），`ToolCallingManager` 调度路径不存在 | 随 Boot 4 升级至 Spring AI 2.x 后删除本条，复测自动 tool 执行仍被禁用且 OWASP 绿灯 |
| 3 | `sha1: 876a5855e43d8295e7276e984cfafb03aa73b11a`（`org.webjars:swagger-ui@5.36.0` 内 `swagger-ui-bundle.js`） | `CVE-2026-144292`、`CVE-2026-140391` | 上游 `swagger-ui` 5.36.0 内嵌 DOMPurify 3.4.17；两条 CVE 需 `SAFE_FOR_TEMPLATES` + 二次模板解析，swagger-ui 不走该路径，且服务默认仅绑定回环 | **独立于 Boot 4**：待 `org.webjars:swagger-ui` 发布内嵌 DOMPurify `>= 3.5.0` 的版本后升级父 POM `swagger-ui.version`（自动同步 `springdoc.swagger-ui.version`）并删除本条 |
| 4 | `sha1: 0b67bb07a5b1bac6bb64447e2b305dc10f1a6279`（`org.webjars:swagger-ui@5.36.0` 内 `swagger-ui-es-bundle.js`） | `CVE-2026-144292`、`CVE-2026-140391` | 同 #3（ES 模块完整产物，sha1 与 base 版不同故单列） | 与 #3 同步升级并删除 |

> 注：父 POM 当前已手动覆盖 `tomcat.version=10.1.61` 与 `jackson3.version=3.1.7` 以跨过对应线内 CVE。迁移 Boot 4 前应继续核对可线内覆盖的传递依赖。

## 3. 前端管理台 `npm audit` 状态（061）

- 已修复：`vite` 由 `6.4.5` 升至 `6.4.6`（`package-lock.json`），消除严重漏洞 `GHSA-p4f5-76q4-ffq7`（网络暴露开发服务器 RCE）。
- `npm audit --omit=dev`：**0 vulnerabilities**（生产产物 `static/admin/**` 无已知依赖漏洞）。
- `npm audit`（含 devDependencies）：残留 **3 moderate**，全部来自 `minimatch`（`GHSA-g3hv-75wg-m249`、`GHSA-c859-jr93-m5j4`）经 `@vue/language-core <= 3.0.1` 传入 `vue-tsc 2.x`。仅用于构建期类型检查，不随 JAR 发布。
- 撤销条件：升级 `vue-tsc >= 3.4.3`（breaking change，需单独回归管理台 `vue-tsc --noEmit && vite build`）。

## 4. Boot 4 正式迁移工作项与验收门禁

1. **宪章与规格前置**：人工修订宪章原则 I 至 Spring Boot 4.x，新建独立 Spec-Kit feature（计划 + 兼容性清单人工复核）。
2. **核心依赖升级矩阵**：
   - `spring-boot-starter-parent` 3.5.16 → 4.x（核对 JDK 21 支持及 Spring Framework `>= 7.0.9`）。
   - `spring-ai` 1.1.8 → 2.x，同步验证 `spring-ai-alibaba` 是否有兼容 2.x 的正式版本（当前阻塞点之一，若滞后需评估替代接入或适配层）。
   - `springdoc-openapi` 2.8.x → 3.x（同时核对 `/v3/api-docs`、`/swagger-ui.html` 与 `swagger-ui.version`）。
   - Hibernate 6.x → 7.x，重点验证 `hibernate-community-dialects` 中 SQLite 方言、`transaction_mode=IMMEDIATE`、`busy_timeout=5000` 及 Flyway V1–V22 双轨（SQLite + PostgreSQL 16）。
   - Jackson 2 / Jackson 3 坐标与序列化行为收敛（重点核对 `BigDecimal` plain 字符串输出、时间格式、`ApiResponse` 5 字段契约含 `traceId=null`）。
   - JUnit 5 → JUnit 6（及 Mockito / AssertJ / Testcontainers 兼容性）。
   - 工程门禁插件验证：Spotless、PMD/阿里 P3C、Checkstyle、SpotBugs + FindSecurityBugs、OWASP Dependency-Check。
3. **关键回归门禁**：
   - 删除 #1、#2 抑制条目后 CI `mvn -B verify` 与 OWASP 独立 job 全绿（含 PostgreSQL 16 service）。
   - `toolSchemaCall_disablesInternalToolExecution` 等禁用自动 tool 执行的测试全绿。
   - SQLite 并发锁竞争（`JpaSessionTodoStoreTest` / `JpaSessionTodoRetryTest` / `JpaSessionManagerConflictTest`）与 `ArtifactRetentionPostgresIT` 全绿。
   - `examples/quickstart/verify.py`、100 并发会话创建 P99 `< 200 ms`、旧版 V7 → V22 升级与干净环境部署通过。
   - 同步核查 `swagger-ui` 是否已内嵌 DOMPurify `>= 3.5.0`，具备条件即删除 #3、#4。
