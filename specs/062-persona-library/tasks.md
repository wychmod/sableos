# Tasks — 人格库（062-persona-library）

**Status**: Implemented（2026-12-21，`mvn -B clean verify` 全绿）

> **入口与口径**：按 [plan.md](./plan.md) 与 [spec.md](./spec.md) 拆解；待人工评审通过后逐项勾选。完成后测试总数以 `target/{surefire,failsafe}-reports/TEST-*.xml` 的 `tests` 属性汇总（勿信 `.txt`）。

## 1. 开工与依赖（H0）

- [x] T001 核对 parent POM（`pom.xml`）、宪章 I/V/VIII、`sableos-core` 既有 `AgentLoader` / `AgentDefinitionFile` / `AgentStore` / `PathBoundaryChecker` 可复用方法与可见性，确认无 Flyway 迁移且零新增第三方依赖。
  - **预期落点**：`pom.xml`、`sableos-persona/pom.xml`（第 10 个模块登记）。

## 2. US1 — 浏览与检索内置及自定义人格（P1，FR-001 ~ FR-003）

- [x] T002 [US1] 新增人格库领域模型与错误码：`Persona`、`PersonaSource`（`BUILTIN`/`CUSTOM`）、`PersonaQuery`、`PersonaDiagnostic`（坏文件隔离告警）、`PersonaException` 与稳定原因码（`BUILTIN_READONLY`、`PERSONA_ID_CONFLICT`、`AGENT_ALREADY_EXISTS`、`INVALID_PERSONA_ID`、`CREDENTIAL_KEY_FORBIDDEN` 等）。
  - **预期落点**：`sableos-persona/src/main/java/com/sableos/persona/`。
- [x] T003 [US1] 编写 12 份内置只读预设 `PERSONA.md`（与 [spec.md §12 个内置人格预设基线清单](./spec.md#12-个内置人格预设基线清单) 逐项对应，不含任何凭据键）。
  - **预期落点**：`sableos-persona/src/main/resources/personas/*.md`。
- [x] T004 [US1] 实现 `PersonaPresetCatalog`：启动期加载并严格校验 12 份预设（数量、必填字段、ID 正则、无重复、UTF-8、大小上限），任意异常快速失败。
  - **预期落点**：`sableos-persona/src/main/java/com/sableos/persona/PersonaPresetCatalog.java`。
- [x] T005 [US1] 实现 `PersonaService` 统一查询：合并内置预设与自定义条目，支持 `source` / `category` / `keyword` 过滤与稳定排序（`source` → `category` → `id`），查无返回 404 语义异常。
  - **预期落点**：`sableos-persona/src/main/java/com/sableos/persona/PersonaService.java`。

## 3. US2 — 自定义人格 CRUD 与只读保护（P2，FR-004 ~ FR-006）

- [x] T006 [US2] 实现 `PersonaBoundaryValidator`：校验 `id` 正则 `^[a-z0-9][a-z0-9-]{1,62}$`、`toRealPath` 边界复检、拒绝外部符号链接、单文件上限（默认 256 KiB）、非法 UTF-8 与 frontmatter 明文凭据键拦截。
  - **预期落点**：`sableos-persona/src/main/java/com/sableos/persona/PersonaBoundaryValidator.java`。
- [x] T007 [US2] 实现 `PersonaStore`：读写 `${sableos.root:.sableos}/personas/<id>/PERSONA.md`，使用按规范化 `id` 分条 `ReentrantLock`（禁 `synchronized` 阻塞 IO）与同目录临时文件原子替换；单条解析失败隔离记录诊断不拖垮列表。
  - **预期落点**：`sableos-persona/src/main/java/com/sableos/persona/PersonaStore.java`。
- [x] T008 [US2] 在 `PersonaService` 补齐 `create` / `update` / `delete` 编排：内置预设改删返回 `BUILTIN_READONLY`，创建与内置重名（忽略大小写）返回 `PERSONA_ID_CONFLICT`，日志动态值使用字面 `replaceAll("[\r\n]", "_")` 净化。
  - **预期落点**：`sableos-persona/src/main/java/com/sableos/persona/PersonaService.java`。
- [x] T009 [US2] boot 与 CLI 装配根接线：新增 `PersonaProperties`、`PersonaConfiguration` 与 `application.yaml` 的 `sableos.persona.*` 默认配置，并在 `SableOsRuntime` 同步登记 Bean。
  - **预期落点**：`sableos-boot/src/main/java/com/sableos/boot/persona/`、`sableos-boot/src/main/resources/application.yaml`、`sableos-cli/src/main/java/com/sableos/cli/SableOsRuntime.java`。

## 4. US3 — Copy-in 实例化为独立 Agent 并完全解耦（P1，FR-007 / FR-008）

- [x] T010 [US3] 实现 `PersonaInstantiator`：生成含 `<!-- instantiated-from: ... -->` 注释但不含运行时引用字段的独立 `AGENT.md`；强制要求显式 `provider.name`（缺失 400）；支持覆写 `provider.model`/`tools`/描述；对未注册推荐工具输出 `warnings` 且不自动扩权。
  - **预期落点**：`sableos-persona/src/main/java/com/sableos/persona/PersonaInstantiator.java`。
- [x] T011 [US3] 实现 `PersonaService.instantiate`：`previewOnly=true` 只读预览零写盘；默认目标 Agent 已存在返回 `409 AGENT_ALREADY_EXISTS`；写入后调用 `AgentLoader.deriveProfile` 校验并通过 `AgentLifecycleService` 注册。
  - **预期落点**：`sableos-persona/src/main/java/com/sableos/persona/PersonaService.java`。
- [x] T012 [US3] 编写 `PersonaInstantiatorTest` 与解耦单测：断言预览零落盘、缺 provider 400、重复创建 409、源自定义人格修改/删除后目标 `AGENT.md` SHA-256 逐字节不变。
  - **预期落点**：`sableos-persona/src/test/java/com/sableos/persona/PersonaInstantiatorTest.java`。
- [x] T013 [US3] 编写 `PersonaPresetCatalogTest`、`PersonaBoundaryValidatorTest` 与 `PersonaStoreTest`（含并发写、重启读回、坏文件隔离与 symlink 逃逸）。
  - **预期落点**：`sableos-persona/src/test/java/com/sableos/persona/`。

## 5. US4 — 管理台、CLI 与 REST 体验一致（P3，FR-009 / FR-010）

- [x] T014 [US4] 实现 `PersonaApiController` 与 `GlobalExceptionHandler` 异常映射：交付 6 个 REST 端点，沿用 5 字段 `ApiResponse<T>` 与 018 `AccessAuthorizer`（`enforced` 写操作与实例化要求管理员）。
  - **预期落点**：`sableos-web/src/main/java/com/sableos/web/api/PersonaApiController.java`、`sableos-web/src/main/java/com/sableos/web/GlobalExceptionHandler.java`。
- [x] T015 [US4] 实现 CLI 子命令：`PersonaCommand`（`list`/`show`/`create`/`delete`）注册至 `SableOsCli`；`ProfileCommand.CreateCommand` 增加 `--persona <id>` 支持。
  - **预期落点**：`sableos-cli/src/main/java/com/sableos/cli/SableOsCli.java`、`command/PersonaCommand.java`、`command/ProfileCommand.java`。
- [x] T016 [US4] 实现管理台 `/admin/personas`：新增 `api/personas.ts` 与 `pages/PersonasPage.vue`（列表/过滤/详情抽屉/自定义 CRUD/预览并创建 Agent 向导），内置只读禁用写按钮，零 `v-html`。
  - **预期落点**：`sableos-web/src/main/frontend/src/api/personas.ts`、`pages/PersonasPage.vue`、`router/`。
- [x] T017 [US4] 补齐中英文文案（`i18n/messages/en.ts`）并手工执行 `npm ci && npm run build` 刷新入库产物 `sableos-web/src/main/resources/static/admin/**`。
  - **预期落点**：`sableos-web/src/main/frontend/src/i18n/messages/en.ts`、`sableos-web/src/main/resources/static/admin/**`。

## 6. 验收与 Harness 门禁（TC-062-01 ~ TC-062-05，H1 ~ H6）

- [x] T018 编写并实跑 `PersonaIT`（覆盖 `TC-062-01` 预设加载检索、`TC-062-02` CRUD 与只读保护/鉴权、`TC-062-03` 路径/软链/凭据拦截、`TC-062-04` 预览实例化与解耦）。
  - **预期落点**：`sableos-boot/src/test/java/com/sableos/boot/persona/PersonaIT.java`。
- [x] T019 实跑 CLI 与管理台端到端验证（`TC-062-05`）：跑 `persona list/show/create/delete` 与 `profile create --persona`，浏览器核对 `/admin/personas` 过滤、CRUD、预览创建、EN/ZH 切换与深浅主题，留证截图与零控制台错误。
  - **实跑记录（2026-12-21）**：真实 fat JAR 的 CLI 五条链路全通过；Playwright + 本机 Chrome 对隔离实例完成列表、过滤、CRUD、预览、实例化、EN/ZH 与删除，零 API `>= 400`、零控制台错误。当前管理台全站仅提供深色主题（`tokens.css` 固定 `color-scheme: dark`，无浅色切换入口），故浅色主题未验证，与本批其余页面一致。
- [x] T020 跨功能回归：实跑 `AgentLoader*`、`AgentStore*`、`AgentLifecycleServiceTest`、`ArchitectureTest`，确认既有行为零退化。
- [x] T021 全局质量门禁：执行 `mvn spotless:apply` 与 `mvn -B clean verify`（Spotless / Checkstyle / 阿里 P3C / SpotBugs 全绿），核对无 `synchronized` 阻塞 IO、CRLF 净化字面形态与 5 字段信封。
- [x] T022 验收留证：产出 `specs/062-persona-library/acceptance-report.md`，记录 `TEST-*.xml` 精确测试数、变更提交与已知边界。
