# 实施计划 · 人格库（`sableos-persona`）

**Feature** `062-persona-library` · **工作分支** `docs/p2-specs` · **日期** 2026-12-20 · **输入** [规格](spec.md)

## Summary

交付 parent POM 的第 10 个独立模块 `sableos-persona`，提供 **12 个随 JAR 内置的只读人格预设**、基于 `.sableos/personas/<id>/PERSONA.md` 的**自定义人格 CRUD**，以及严格 **copy-in（复制实例化）** 生成独立 `.sableos/agents/<agentName>/AGENT.md` 的能力。不新增数据库表或 Flyway 迁移，不改动 `sableos-core` 的 ReAct 循环或 `Profile` 运行模型。

- **US1（P1）** 启动期校验并加载 12 个内置只读预设，合并自定义人格目录提供按 `source` / `category` / `keyword` 过滤与稳定排序的统一查询。
- **US2（P2）** 交付自定义人格文件持久化、按规范化 `id` 分条 `ReentrantLock` + 同目录原子替换、内置只读保护（`BUILTIN_READONLY` / `PERSONA_ID_CONFLICT`）、路径/符号链接/明文凭据校验。
- **US3（P1）** 交付严格 copy-in 实例化（支持 `previewOnly=true`、显式覆写 `provider.name`/`provider.model`/`tools`、默认禁止覆盖已有 Agent 返回 `409`），生成后经 `AgentLoader.deriveProfile` 校验并通过 `AgentLifecycleService` 注册。
- **US4（P3）** 交付 REST API（5 字段 `ApiResponse` + 018 `AccessAuthorizer`）、CLI（`sableos persona ...` 与 `sableos profile create --persona`）以及管理台 `/admin/personas` 双语页面（零 `v-html`，构建产物入库）。

## Technical Context

| 维度 | 设计 |
| --- | --- |
| 运行时与构建 | JDK 21，Spring Boot 3.5.16，Maven 多模块与同一可执行 fat JAR；新增第 10 个模块 `sableos-persona` |
| 存储 | 无 Flyway 迁移。内置 12 份预设置于 `classpath:personas/<id>.md`；自定义人格持久化于 `${sableos.root:.sableos}/personas/<id>/PERSONA.md` |
| 依赖复用 | `sableos-persona` 仅依赖 `sableos-core`、SnakeYAML 与 JDK 标准库；复用 `AgentLoader`、`AgentDefinitionFile`、`AgentStore`、`PathBoundaryChecker` 既有解析与边界校验能力 |
| 并发与 IO | 按规范化 `id` 分条 `ReentrantLock` 保护同 ID 并发写入（严禁 `synchronized` 包裹阻塞文件 IO）；写入采用同目录临时文件 + 原子移动 |
| 安全边界 | `id` 正则 `^[a-z0-9][a-z0-9-]{1,62}$`；`toRealPath` 边界复检与拒绝外部 symlink；单文件默认上限 `256 KiB`；frontmatter 禁止 `api-key`/`apiKey`/`token`/`secret`/`password`；日志动态值保持字面 `replaceAll("[\r\n]", "_")` |
| 鉴权与契约 | REST 沿用 5 字段 `ApiResponse<T>`（含 `traceId`，不加 `NON_NULL`）与 018 `AccessAuthorizer`；写操作与实例化在 `enforced` 模式下要求管理员主体 |
| 前端构建 | `sableos-web/src/main/frontend/` 新增 `PersonasPage.vue`、`api/personas.ts`、路由与 `i18n/messages/en.ts`；改完必须手工 `npm ci && npm run build` 刷新 `static/admin/**` |
| 测试与门禁 | JUnit 5、AssertJ、MockMvc、`@TempDir`；覆盖 `TC-062-01`..`TC-062-05`、`ArchitectureTest`；沿用 Spotless / Checkstyle / 阿里 P3C / SpotBugs / CI OWASP |

## Constitution Check

| 原则 | Phase 0 门槛 | Phase 1 复核 |
| --- | --- | --- |
| I | 同一 JDK 21 / Boot 3 单体 | 复用既有 `SableOsRuntime` 装配根，零外部中间件 |
| II | 保留自实现 ReAct | 不触碰 `ReActLoop` 或 `AgentService` 执行链 |
| III | 禁用 Spring AI 自动工具执行 | 人格库不调用 Spring AI 或工具执行器 |
| IV | 保留显式 Provider 映射 | `instantiate` 要求显式传 `provider.name`，禁止猜测或静默回落 |
| V | Tool 保持单模块 | 独立 `sableos-persona` 模块，不并入 `sableos-tool` |
| VI | 审计继续落库 | 无新增审计表；实例化创建的 Agent 后续运行继续走既有 `runs` / `llm_calls` / `tool_invocations` |
| VII | 沿用 Sandbox | 不自动授工具权限；模板 `recommended_tools` 未注册时仅输出 `warnings` |
| VIII | 严守单目录 Agent 与模块边界 | copy-in 生成完全独立 `.sableos/agents/<name>/AGENT.md`，无运行时动态引用 |
| IX | US1–US4 各自可独立验收 | `TC-062-01`..`TC-062-05` 分别验证预设检索、CRUD/保护、安全边界、copy-in 解耦与三端一致 |

前后两次核对无宪章例外，无需修订 `constitution.md`。

## Project Structure

### 规格产物

```text
specs/062-persona-library/
├── spec.md
├── plan.md
└── tasks.md
```

### 实施落点

| 模块与路径 | 计划 |
| --- | --- |
| `pom.xml` | `<modules>` 与 `<dependencyManagement>` 登记 `sableos-persona`（第 10 模块） |
| `sableos-persona/pom.xml` | 新建模块 POM，依赖 `sableos-core`、SnakeYAML 与测试依赖（无新增第三方库） |
| `sableos-persona/src/main/java/com/sableos/persona/` | 新增 `Persona.java`、`PersonaSource.java`、`PersonaQuery.java`、`PersonaPresetCatalog.java`、`PersonaStore.java`、`PersonaBoundaryValidator.java`、`PersonaInstantiator.java`、`PersonaService.java`、`PersonaException.java` 与错误码常量 |
| `sableos-persona/src/main/resources/personas/*.md` | 内置 12 份只读预设（`software-engineer`、`code-reviewer`、`qa-engineer`、`system-architect`、`sre-troubleshooter`、`security-auditor`、`product-analyst`、`data-analyst`、`research-assistant`、`technical-writer`、`support-specialist`、`general-assistant`） |
| `sableos-boot/src/main/java/com/sableos/boot/persona/` | 新增 `PersonaProperties.java`、`PersonaConfiguration.java`（装配 `PersonaPresetCatalog`、`PersonaStore`、`PersonaInstantiator`、`PersonaService`） |
| `sableos-boot/src/main/resources/application.yaml` | 新增 `sableos.persona.{dir,max-file-bytes,custom-write-enabled}` 默认配置 |
| `sableos-web/src/main/java/com/sableos/web/api/PersonaApiController.java` | 交付 `GET/POST/PUT/DELETE /api/v1/personas` 与 `POST /api/v1/personas/{id}/instantiate`，接入 018 `AccessAuthorizer` 与 5 字段 `ApiResponse` |
| `sableos-web/src/main/java/com/sableos/web/GlobalExceptionHandler.java` | 补齐 `PersonaException` 到 `400` / `403` / `404` / `409` 及稳定原因码映射 |
| `sableos-cli/src/main/java/com/sableos/cli/SableOsCli.java`、`command/PersonaCommand.java`、`command/ProfileCommand.java` | 注册 `persona`（`list`/`show`/`create`/`delete`）子命令；`ProfileCommand.CreateCommand` 新增 `--persona` 参数 |
| `sableos-cli/src/main/java/com/sableos/cli/SableOsRuntime.java` | 在统一装配根补充 `sableos-persona` Bean 装配（保持 CLI 与 `serve` 口径一致） |
| `sableos-web/src/main/frontend/src/` | 新增 `api/personas.ts`、`pages/PersonasPage.vue`，更新 `router/`、`i18n/messages/en.ts` 与导航菜单；执行 `npm ci && npm run build` 刷新 `static/admin/**` |
| `sableos-boot/src/test/java/com/sableos/boot/persona/PersonaIT.java` | 端到端集成测试覆盖 `TC-062-01`..`TC-062-04` 及 `enforced` 鉴权校验 |

> **复用核验备注**：若 `sableos-persona` 需要复用 `sableos-core` 既有 frontmatter/路径解析辅助方法且当前为包私有，仅做最小可见性提升或抽提纯静态助手，不改任何既有行为与对外契约。

### 依赖与顺序

1. **H0**：核对 parent POM、`AgentLoader` / `AgentDefinitionFile` / `AgentStore` / `PathBoundaryChecker` 可见性、确认零迁移与零新增依赖。
2. **US1**：先建 `sableos-persona` 模块骨架、领域模型、12 份内置预设与 `PersonaPresetCatalog` 启动校验，跑通空工作区查询。
3. **US2**：交付 `PersonaBoundaryValidator` 与 `PersonaStore`（含分条 `ReentrantLock`、原子写、内置只读保护、坏文件隔离告警）。
4. **US3**：交付 `PersonaInstantiator` 与 `PersonaService.instantiate`（预览、冲突拒绝、`AgentLoader.deriveProfile` 复检、`AgentLifecycleService` 注册与解耦验证）。
5. **US4**：交付 REST 控制器、CLI 子命令（`persona` 与 `profile create --persona`）、管理台 `/admin/personas` 与构建产物入库。
6. **验证**：按 `TC-062-01`..`TC-062-05` 实跑单测、`PersonaIT`、管理台浏览器检查、`mvn -B clean verify` 并补齐 `acceptance-report.md`。

## Complexity Tracking

无需宪章例外。纯文件系统 + copy-in 设计把复杂度收敛在单一独立模块内，与 `063`（知识库）、`064`（IM 渠道）、`065`（多节点协调）零强耦合。
