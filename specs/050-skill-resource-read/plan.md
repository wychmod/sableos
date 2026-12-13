# Implementation Plan: 按当前 Agent 的 Skill 绑定读取包内参考资料

**Branch**: `wychmod/spec-050` | **Date**: 2026-12-13 | **Spec**: [spec.md](./spec.md)

**Input**: Feature specification from `/specs/050-skill-resource-read/spec.md`

## Summary

一条链路、两处改动、零迁移：

1. **core 端口**：`ContextLoader.readBoundSkillResource(agentName, skillName, relativePath)`。它复用
   `readBoundSkillBody` 的绑定校验（名称 → 软链 → 真实目录落在 `skillsRoot` 内 → 含 `SKILL.md`），
   再接四道路径/内容判定（相对路径静态校验 → 归一化前缀 → `toRealPath` 二次前缀 → 普通文件），
   最后按「上限 + 1」读取并判二进制。返回 `BoundSkillResource`（只带 Skill 名 + 包内相对路径 + 文本 + 字节数）。
2. **工具**：`SkillTools.loadSkillResource`（`@Tool(name = "load_skill_resource")`），只读 / 可并行 / `READ_ONLY`，
   结果首行带来源，`ToolAuditArgumentMinimizer` 登记保留 `skillName` + `path`。

配置键 `sableos.skills.resource.max-bytes`（默认 262144）由 `SkillResourceProperties` 绑定，经
`ReactConfiguration.contextLoader` 注入 `ContextLoader` 的新六参构造器。

## Technical Context

**Language/Version**: JDK 21（`maven.compiler.release=21`）。

**Primary Dependencies**: 零新增第三方依赖。只用 `java.nio.file` / `java.util` / 既有 SLF4J；core 侧不引入任何
新库（`ContextLoader` 已依赖 `java.nio.file`）。

**Storage**: **零新增表、零新增 Flyway 迁移**（当前最高 V20）。本特性不写库，读取结果只回给模型并经既有
`tool_invocations` 审计。

**Testing**: JUnit 5 + AssertJ。三组新用例：
- `sableos-core`：`ContextLoaderSkillResourceTest`（33 条，绑定隔离 / 路径攻击 / 内容边界 / 装配）；
- `sableos-tool`：`SkillToolsTest`（6 条，渲染形态与上下文边界）；
- `sableos-boot`：`SkillResourceReadIT`（6 条，真实 `ToolExecutor` + 真 SQLite 审计）与
  `SkillResourceConfigurationTest`（5 条，配置绑定与接线）。
既有清单类用例同步扩充：`ToolBeanScanStartupTest` / `ToolAuditArgumentMinimizerTest` /
`ToolAttributesClassificationTest` / `SableToolContractTest` / `ToolSandboxWiringTest`。

**Target Platform**: Linux / Windows / macOS 单机与 CI。软连接语义是核心依赖：Windows 上建软链需要开发者模式或管理员，
测试环境已具备（本机实测 `Files.createSymbolicLink` 可用）；不可用的平台沿用 028 既有做法（测试内建链、失败即失败，
不静默跳过——跳过会让这条安全能力在 CI 上失去证据）。

**Project Type**: Maven 多模块单体（9 模块，不新增模块）。

**Performance Goals**: 单次读取 O(文件大小)；复用 046 的「上限 + 1」单次流式读取，不做整文件预读再判大小。
上限 256 KiB 时一次 `readNBytes` 即可完成，无需分块。

**Constraints**:

- `ArchitectureTest` 红线：**不得**新增 `core → tool` 依赖边；端口与校验全在 `sableos-core`，
  `sableos-tool` 只消费（与 021 / 025 / 028 同向）。
- 不得用 `synchronized` 包阻塞调用：本特性无锁、无共享可变状态（`ContextLoader` 每次现读，字段全 `final`）。
- 跨线程不新增 `ThreadLocal` / `TaskDecorator`：本特性不引入任何上下文载体，Agent 名仍从既有
  `ProfileContext`（普通 `ThreadLocal`）读。
- `SkillNotBoundException` 的**既有构造器与文案不变**；新增的 `protected SkillNotBoundException(String)` 只服务子类。
- CRLF 净化的 `replaceAll("[\r\n]", "_")` 字面形态不动（两个新异常类里的 `safe` 均按此写法）。
- `.sableos/skills/**` **不进**全局文件白名单（进白名单就破坏按 Agent 隔离，见 spec Clarifications 第 1 条）。
- 内置工具清单是**多份**硬编码（boot / cli / tool 三个模块），改一处必须同步其余，见 tasks T010–T013。

**Scale/Scope**: 3 个新 core 类型（`BoundSkillResource` / `SkillResourceRejectedException` /
`SkillResourceTooLargeException`）、1 个新 boot 配置记录、1 个新工具方法、1 个新配置键、5 份清单/断言同步、4 个新测试类。

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

| 原则 | 判定 | 依据 |
| --- | --- | --- |
| I. JDK 21 + Boot 3.x 单体 | ✅ PASS | 不新增模块、不新增依赖；不引入非 JDK 21 特性 |
| II. 自实现 ReAct 循环 | ✅ PASS | 工具仍由 `ReActLoop` + `ToolExecutor` 调度，不触碰循环引擎 |
| III. Spring AI 只用一半 | ✅ PASS | 只用 `@Tool` / `@ToolParam` schema 生成；不启用自动执行 |
| IV. Provider 显式映射 | ✅ PASS | 不改 `ProviderService` |
| V. Tool 单模块 + Agent 目录归 core | ✅ PASS | 端口在 `sableos-core/context`（Agent/Skill 归 ContextLoader），工具方法在 `sableos-tool`，无新模块 |
| VI. 审计 day one 落库 | ✅ PASS | 工具调用经既有 `ToolExecutor` 落 `tool_invocations`；048 最小化规则登记后仍保留 `skillName` + `path` |
| VII. Sandbox 接口先行 | ✅ PASS | 不新增沙箱动作类型；`load_skill_resource` 按 028 先例登记 `EXEMPTIONS` 并写明「路径由 ContextLoader 强校验」的理由 |
| VIII. 范围收敛 | ✅ PASS | 只是 Skill 渐进式披露的第三段，不引入治理功能 |
| IX. 每个 US 可演示 | ✅ PASS | US1/2/3 分别由 core 单测 + 真实 `ToolExecutor` 集成用例演示 |

**Verdict**: **PASS**（无宪章违例，无需豁免）。

## Project Structure

### Documentation (this feature)

```text
specs/050-skill-resource-read/
├── spec.md              # 本特性规格（含 Clarifications 与范围之外）
├── plan.md              # 本文件
├── tasks.md             # 任务与勾选
└── acceptance-report.md # 验收结论、用例数、命令与结果
```

### Source Code (repository root)

```text
sableos-core/src/main/java/com/sableos/core/
├── context/ContextLoader.java                  # 修改：新增 readBoundSkillResource + 六参构造器 + 路径/读取辅助
└── skill/
    ├── BoundSkillResource.java                 # 新增：返回记录（skillName / relativePath / mediaType / content / bytes）
    ├── SkillResourceRejectedException.java     # 新增：路径与绑定拒绝（继承 SkillNotBoundException）
    ├── SkillResourceTooLargeException.java     # 新增：超字节上限（REASON_CODE = RESOURCE_TOO_LARGE）
    └── SkillNotBoundException.java             # 修改：新增 protected SkillNotBoundException(String) 供子类使用

sableos-core/src/main/java/com/sableos/core/security/
└── ToolAuditArgumentMinimizer.java             # 修改：登记 load_skill_resource（保留 skillName + path）

sableos-tool/src/main/java/com/sableos/tool/builtin/
└── SkillTools.java                             # 修改：新增 loadSkillResource（READ_ONLY + parallelizable）

sableos-boot/src/main/java/com/sableos/boot/
├── skill/SkillResourceProperties.java          # 新增：sableos.skills.resource.max-bytes
└── react/ReactConfiguration.java               # 修改：contextLoader 注入资源上限；启用新配置记录

sableos-cli/src/main/java/com/sableos/cli/command/ToolListCommand.java  # 修改：静态清单补齐（原停在 15 项）

sableos-boot/src/main/resources/application.yaml # 修改：新增 sableos.skills.resource.max-bytes 与注释
```

**Structure Decision**: 沿用既有 9 模块布局。端口与全部校验放在 `sableos-core`（`ContextLoader` 既有职责就是
「按 Agent 解析上下文来源」，Skill 绑定校验只有这一处实现）；`sableos-tool` 只做「取当前 Agent + 渲染结果」；
配置装配在 `sableos-boot`。与 028 的 `readBoundSkillBody` 完全同构，便于复用与对照。

## 关键设计

### 1. 校验顺序就是安全不变量

七步顺序（任何一步失败都在「打开文件」之前抛出）：

| # | 检查 | 失败原因码 |
| --- | --- | --- |
| 1 | Agent / Skill 名合法 | `NOT_BOUND`（与 028 同一文案） |
| 2 | 绑定软链存在且 `isSymbolicLink` | `NOT_BOUND` |
| 3 | 真实 Skill 目录落在 `skillsRoot.toRealPath()` 内且含 `SKILL.md` | `NOT_BOUND` |
| 4 | `relativePath` 静态校验（空 / NUL / 绝对 / 盘符 / 反斜杠 / `..`） | `PATH_INVALID` / `PATH_ABSOLUTE` / `PATH_TRAVERSAL` |
| 5 | `skillDir.resolve(p).normalize()` 仍以 `skillDir` 为前缀 | `PATH_OUTSIDE_SKILL` |
| 6 | `toRealPath()` 后**再判**前缀，且 `isRegularFile` | `PATH_OUTSIDE_SKILL` / `RESOURCE_NOT_FOUND` / `NOT_REGULAR_FILE` |
| 7 | 读取（上限 + 1）→ 二进制 → 返回 | `RESOURCE_TOO_LARGE` / `BINARY_NOT_SUPPORTED` / `READ_FAILED` |

**为什么第 5 步和第 6 步都要**：第 5 步是纯字符串前缀判（挡住 `..` 规范化后越界），第 6 步跟随软链（挡住「包内
`references/` 本身是指向 `/etc` 的软链」）。只做前者的实现会在「中间目录被替换成软链」时静默读包外文件。

**`..` 判两次（原始分段 + 归一化结果）**：原始分段判拒绝一切显式 `..` 段——包括 `references/../SKILL.md` 这类
归一化后落在包内的写法。允许后者意味着「本工具认不认 `..`」取决于当前平台的 `Path.normalize()` 实现，行为会随
JDK / 文件系统漂移；直接拒绝让语义唯一。归一化结果的前缀判作为第二道，兜住实现差异带来的漏网。

**为什么第 4 步要额外拒绝反斜杠**：`references\debugging.md` 在 Linux 是一个合法文件名，在 Windows 是两级目录。
允许它意味着同一次工具调用在两端读到不同内容；只接受 `/` 让语义唯一。

### 2. 为什么新增 `protected SkillNotBoundException(String)`

`SkillResourceRejectedException` 需要自定义 message，但父类型已有 `(String, String)` 与 `(String, Throwable)`；
再加一个 `(String, Throwable)` 会让子类 `super(msg, null)` 编译期产生重载歧义（本特性实际踩到，编译器报
「对 SkillNotBoundException 的引用不明确」）。只加 `(String)` 一个构造器即可，且不改变既有两条构造器的任何行为。

### 3. 两个异常为什么分离

`SkillResourceTooLargeException` **不**继承 `SkillNotBoundException`：超限说明「绑定是好的、文件也确实在包里」，
把它伪装成「未绑定」会让上层诊断给出错误修复建议（去建软链）。把「拒绝」（路径/绑定）与「超限」（内容规模）
分成两个类型，调用方按类型就能分流。

### 4. 与 046 的界各自独立

| 配置键 | 作用于 | 默认 |
| --- | --- | --- |
| `sableos.context.rules.max-file-bytes` | `AGENT.md` 正文来源 + bootstrap | 1 MiB |
| `sableos.skills.resource.max-bytes` | `load_skill_resource` 读到的包内资源 | 256 KiB |

两者都按「上限 + 1」探测、都在启动期校验非正 / `Integer.MAX_VALUE`。合并会让「Skill 里放一份 300 KiB 参考文档」
被 1 MiB 规则文件上限之外的另一处逻辑误伤，或反过来让 046 的规则文件保护被放宽。

### 5. 内置工具清单是多份硬编码，必须同步

`ToolBeanScanStartupTest.BUILTIN_TOOLS`（boot 测试）、`ToolListCommand.BUILTIN_TOOLS`（cli 轻命令）、
`ToolAuditArgumentMinimizer.RULES`（core 安全）、`SableToolContractTest.OPTIONAL_PARAMETERS`（tool 契约）、
`ToolAttributesClassificationTest` 的 `expectedParallel`（tool 分类）各自维护一份。新增工具漏一处即红：
这些用例已把「清单齐全」变成 CI 红线，本规格的 T010–T013 就是逐份补齐。

## Complexity Tracking

> 无宪章违例，本节留空。
