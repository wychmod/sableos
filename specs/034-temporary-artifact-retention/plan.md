# 实施计划 · 临时产物保留与清理

**Feature** `034-temporary-artifact-retention` · **工作分支** `main` · **日期** 2026-12-03 · **输入** [规格](spec.md)

## Summary

管理员先按类别和工作区查看已登记临时产物，确认过期候选后显式提交一个有限批次。保留期、正在使用的引用、活跃运行和物理存储边界在真正删除前重查。数据库记录每一项资格及结果。019 工具结果缓存、025 任务快照、030 试跑临时附件经过同一个引用门禁。原始业务记录从既有授权入口继续回查。

- **US1** 交付三类生命周期登记、保留期解释、保护原因、只读分页预览和管理授权。
- **US2** 交付按 ID 批次、受保护引用与清理互斥、逐项结果、故障对账及生产端过期提示。

## Technical Context

| 维度 | 设计 |
| --- | --- |
| 运行时与构建 | JDK 21，Spring Boot 3.5.16，Maven 多模块与同一 fat JAR。现有 Spring MVC、Spring Data JPA、Flyway 和本地文件系统 |
| 存储 | 两份 `V20__temporary_artifacts.sql`，复用 SQLite（默认）及 PostgreSQL。短事务持久化登记、保护引用及清理流水。文件存于类别受管目录 |
| 测试与门禁 | JUnit 5、AssertJ、MockMvc、临时工作区、注入时钟及门闩。沿用 Spotless、Checkstyle、阿里 P3C / PMD 6.55.0、SpotBugs / Find Security Bugs 与 CI OWASP |
| 性能边界 | 预览每页最多 100 条，清理每批最多 100 项，同一工作区至多一个清理执行者。资格事务持锁期仅做数据库操作，文件 I/O 在事务外执行 |
| 部署范围 | 单运行实例拥有其受管工作区和存储根。路径保护无法验证时保留并报告。首版为服务模式显式管理入口，三类保留期由部署配置提供 |

## Constitution Check

| 原则 | Phase 0 门槛 | Phase 1 复核 |
| --- | --- | --- |
| I | 同一 JDK 21 / Boot 3 单体 | 复用既有装配、线程上下文与数据库 |
| II | 保留自实现 ReAct | 清理从管理入口触发，使用运行状态保护产物 |
| III | 禁用 Spring AI 自动工具执行 | 回查与清理没有 Spring AI 工具调用 |
| IV | 保留显式 Provider 映射 | 只引用与活跃运行或既有审计关联的 ID |
| V | Tool 保持单模块 | 019 和 025 的生产端继续使用原有模块与契约 |
| VI | 审计继续落库 | V20 记录每批及逐件状态，原始模型和工具审计仍独立保存 |
| VII | 沿用 Sandbox | 删除通过现有 `ActionType.FILE_WRITE` 校验，进一步校验登记范围、目录和对象身份 |
| VIII | 收敛在运行时运维 | 对本工作区临时派生物提供预览和清理，复用 018 认证授权 |
| IX | US1、US2 各可演示 | [Quickstart](quickstart.md) 追溯四个必验用例及 H0–H6 |

前后两次核对无宪章例外。[研究记录](research.md) 给出取舍。

## Project Structure

### 规格产物

```text
specs/034-temporary-artifact-retention/
├── spec.md
├── plan.md
├── research.md
├── data-model.md
├── quickstart.md
└── contracts/
    ├── artifact-core.md
    └── cleanup-admin-api.md
```

### 实施落点

| 模块与路径 | 计划 |
| --- | --- |
| `sableos-core/src/main/java/com/sableos/core/artifact/` | 新增 `TemporaryArtifactRegistry.java`、`ArtifactCleanupService.java` 及领域类型，保留 018 运行与身份端口 |
| `sableos-storage/src/main/java/com/sableos/storage/artifact/` | 新增 `JpaTemporaryArtifactStore.java` 和清理流水适配器。数据库序列化点集中在登记写事务 |
| `sableos-storage/src/main/resources/db/migration/{sqlite,postgresql}/V20__temporary_artifacts.sql` | 新增双轨登记、有效引用及逐项流水结构 |
| `sableos-tool/src/main/java/com/sableos/tool/artifact/ManagedArtifactStorage.java` | 新增受管文件适配器，接现有 `sableos-tool/src/main/java/com/sableos/tool/sandbox/Sandbox.java`，与 025 快照生产端协作 |
| 019 `ToolResultRefStore`、025 回退服务、030 报告服务 | 增补登记、读取引用及过期展示，参见 [内核契约](contracts/artifact-core.md#3-生产端集成) |
| `sableos-cli/src/main/java/com/sableos/cli/SableOsRuntime.java`、`sableos-cli/src/main/java/com/sableos/cli/command/ServeCommand.java` | 复用装配根。Serve 接入清理工作器与启动对账，依赖 018 运行收敛 |
| `sableos-web/src/main/java/com/sableos/web/api/ArtifactCleanupController.java` | 新增工作区清理 REST 门面，复用 `sableos-web/src/main/java/com/sableos/web/GlobalExceptionHandler.java` |
| `sableos-boot/src/main/resources/application.yaml` | 加入三类保留期配置，并沿用 `workspace.root` 与数据库阈值 |
| `sableos-boot/src/test/java/com/sableos/boot/ArtifactRetentionIT.java`、`ArtifactRetentionPostgresIT.java`（同包） | 新增集成夹具，运行四个必验用例并验证两个数据库分支 |

### 依赖与顺序

1. 定稿 018 身份、运行终态和恢复约定，核实 019、025 与 030 生产端及读取端能同时接入保护门禁。
2. 在 V18 试跑迁移和 V19 模型恢复迁移已发布或同时发布的构建中落地 V20，沿用升序迁移。交付 US1 的数据模型、范围核验、保留配置与预览。
3. 交付 US2 的共享资格事务、文件适配器、批次 API、失败重试和启动对账。
4. 按 [Quickstart](quickstart.md) 实跑，保留 H0–H6 证据。设计审阅后进入 checklist。此处验收命令及测试类均是实施目标。

## Complexity Tracking

无需宪章例外。单独的有效引用及逐件流水支持 FR-003 的事务互斥、FR-004 的失败对账和 FR-006 的可查结果。逻辑状态详见 [数据模型](data-model.md)。
