# 实施计划 · 规则文件读取限额与工作区级 bootstrap 默认清单

**Feature** `046-context-file-limits-and-workspace-bootstrap` · **工作分支** `feature/backlog-spec-kit` · **日期** 2026-12-11 · **输入** [规格](spec.md)

## Summary

给 `ContextLoader` 的规则文件读取加一层**单文件字节上限**：超限即整体失败、绝不发半份规则；再给所有 Agent 加一份
**工作区级 `bootstrap` 默认清单**：工作区配置一次，现有与新建 Agent 都自动加载，先默认后 Agent、按规范化相对路径去重。

- **US1（P1）** 单文件字节上限：普通 / 恰好上限 / 超限三态，超限 fail-fast 并点名相对路径与上限，零模型调用。
- **US2（P2）** 工作区默认清单：默认空 = 行为不变；默认 + Agent 有序合并、去重、对所有 Agent 生效。

两段都落在同一处装配链：`ContextBudgetProperties`（配置绑定）→ `ReactConfiguration.contextLoader`（装配）→
`ContextLoader`（读取与合并）。**不新增 Flyway 迁移、不改审计表、不新增依赖。**

## Technical Context

| 维度 | 设计 |
| --- | --- |
| 运行时与构建 | JDK 21，Spring Boot 3.5.16，Maven 多模块；复用既有 `sableos.context.*` 配置前缀 |
| 配置绑定 | `ContextBudgetProperties`（`@ConfigurationProperties(prefix = "sableos.context")`）新增 `rules.max-file-bytes` 与 `bootstrap.defaults` 两段；record + `@DefaultValue`，包装类型区分「没配」与「配错」 |
| 读取实现 | `ContextLoader.readRuleFile`：`Files.newInputStream` + `readNBytes(max+1)`，先判超限再解码 UTF-8；不先整读 |
| 错误映射 | 新增 `ContextRuleFileTooLargeException`（`RuntimeException`，非 `IllegalArgumentException`）：018 `RunCoordinator.reasonOf` → `CONTEXT_RULE_FILE_TOO_LARGE`；`DefaultSingleRunService` 同码；`GlobalExceptionHandler` → 400 |
| 合并语义 | `ContextLoader.mergedBootstrap`：`workspaceDefaults → profile.bootstrap()`，`LinkedHashSet` 按 `Path.normalize()` 后的 `/` 分隔文本去重 |
| 测试与门禁 | JUnit 5 + AssertJ + `@TempDir` + `ApplicationContextRunner`；沿用 Spotless / Checkstyle / P3C / SpotBugs / CI OWASP |
| 性能边界 | 读取按上限 + 1 字节，内存占用与规则文件体积同阶，不因上限值分配缓冲区；去重只做路径字符串运算，无文件 IO |

## Constitution Check

| 原则 | Phase 0 门槛 | Phase 1 复核 |
| --- | --- | --- |
| I | 同一 JDK 21 / Boot 3 单体 | 只新增一个异常类与两个配置键，无新模块 |
| II | 保留自实现 ReAct | 不改 `ReActLoop` 循环；只在组装阶段更早失败 |
| III | 禁用 Spring AI 自动工具执行 | 与本规格无关，未触碰 |
| IV | 保留显式 Provider 映射 | 未触碰 |
| V | Tool 保持单模块 | `ContextLoader` 属上下文层，不是 Tool；本规格不动 Tool 模块 |
| VI | 审计继续落库 | 无迁移、无审计表变更；运行终态经既有 `runs` 表记录 |
| VII | 沿用 Sandbox | 规则文件读取本来就不经 Sandbox（Agent 目录归 `ContextLoader`），本规格不改变该边界 |
| VIII | 收敛在运行时内核 | 只新增配置键与读取闸门，无治理层扩张 |
| IX | US1、US2 各可演示 | 见 tasks.md 的 T01x 测试与验收报告，两段都可独立跑 |

前后两次核对无宪章例外。代码不引入 `synchronized`、不引入 `InheritableThreadLocal`、不新增 `TaskDecorator`，
`ContextLoader` 仍是无状态只读协作者（只多两个 final 字段）。

## Project Structure

### 规格产物

```text
specs/046-context-file-limits-and-workspace-bootstrap/
├── spec.md
├── plan.md
├── tasks.md
└── acceptance-report.md
```

（本 feature 无 `research.md` / `data-model.md` / `contracts/`：无新数据模型、无新对外 API，配置键与错误句式已在
`spec.md` 的 Requirements / Clarifications 里写清。）

### 实施落点

| 模块与路径 | 计划 |
| --- | --- |
| `sableos-core/src/main/java/com/sableos/core/context/` | 新增 `ContextRuleFileTooLargeException.java`；改 `ContextLoader.java`（字节上限读取、工作区默认清单合并与去重、相对路径定位） |
| `sableos-core/src/main/java/com/sableos/core/run/` | `RunCoordinator.reasonOf` 增加新原因码；`DefaultSingleRunService.errorOf` 同码透传 |
| `sableos-core/src/main/java/com/sableos/core/preflight/PreflightServiceImpl.java` | 规则文件超限原样上抛，不被折成「Agent 配置无法读取」 |
| `sableos-boot/src/main/java/com/sableos/boot/prompt/ContextBudgetProperties.java` | 新增 `RuleFiles` / `BootstrapFiles` 两段与访问器，构造期校验 |
| `sableos-boot/src/main/java/com/sableos/boot/react/ReactConfiguration.java` | `contextLoader` 注入 `ContextBudgetProperties`，传默认清单与上限 |
| `sableos-boot/src/main/resources/application.yaml` | 新增 `sableos.context.rules.max-file-bytes` 与 `sableos.context.bootstrap.defaults`（含注释与示例） |
| `sableos-web/src/main/java/com/sableos/web/GlobalExceptionHandler.java` | 新异常 → 400 专用 handler |
| 测试 | core `ContextLoaderRuleFileLimitsTest`（US1 + US2）、`ContextLoaderTest` 回归、`RunCoordinatorTest` / `DefaultSingleRunServiceTest` 原因码；boot `ContextRuleFilesConfigurationTest`；web `GlobalExceptionHandlerTest` 400 映射 |

## Complexity Tracking

无宪章例外，无需要额外解释的复杂度。
