# 验收报告 — 按当前 Agent 的 Skill 绑定读取包内参考资料（050）

**Feature**: `050-skill-resource-read` · **Flyway**: **无新增迁移**（最高仍为 V20） · **验收日期**: 2026-12-13

**分支**: `wychmod/spec-050`（worktree `spec-050`，基线 `main@05b4e5f`）

## 1. 交付范围

| 层 | 交付物 |
| --- | --- |
| core | `ContextLoader.readBoundSkillResource(agent, skill, relativePath)`：七步校验（名称 → 软链 → 真实目录落在 `skillsRoot` 内 → 相对路径静态校验 → 归一化前缀 → `toRealPath` 二次前缀 + 普通文件 → 上限 + 二进制）；新增六参构造器（旧三参 / 五参委托到它）；`maxSkillResourceBytes()` 访问器 |
| core | `BoundSkillResource`（`skillName` / `relativePath` / `mediaType` / `content` / `bytes`）、`SkillResourceRejectedException`（继承 `SkillNotBoundException`，带 `reasonCode`）、`SkillResourceTooLargeException`（`REASON_CODE = RESOURCE_TOO_LARGE`）；`SkillNotBoundException` 新增 `protected (String)` 构造器供子类使用 |
| core | `ToolAuditArgumentMinimizer` 登记 `load_skill_resource → load-skill-resource`，保留 `skillName` + `path` |
| tool | `SkillTools.loadSkillResource`：`@Tool(name="load_skill_resource")`，`@ToolAttributes(readOnly, parallelizable, READ_ONLY)`；结果首行 `[skill=… path=… type=… bytes=…]`；空文件渲染「（空文件）」 |
| boot | `SkillResourceProperties`（`sableos.skills.resource.max-bytes`，默认 262144，非正 / `MAX_VALUE` 启动期失败）；`ReactConfiguration.contextLoader` 三参装配 |
| cli | `ToolListCommand.BUILTIN_TOOLS` 从 15 项补齐到 28 项（既有缺陷收口，见 §2.5） |
| 配置 | `application.yaml` 新增 `sableos.skills.resource.max-bytes: 262144` 与「两个独立的界」注释 |

未新增 Maven 模块、未新增第三方依赖、未新增 Flyway 迁移；`ArchitectureTest` 全绿（校验全在 core，tool 只消费）。

## 2. 关键设计口径

### 2.1 校验顺序就是安全不变量

七步顺序（任何一步失败都在「打开文件」之前抛出）：

| # | 检查 | 失败原因码 |
| --- | --- | --- |
| 1 | Agent / Skill 名合法 | `NOT_BOUND`（与 028 同一文案） |
| 2 | 绑定软链存在且 `isSymbolicLink` | `NOT_BOUND` |
| 3 | 真实 Skill 目录落在 `skillsRoot.toRealPath()` 内且含 `SKILL.md` | `NOT_BOUND` |
| 4 | `relativePath` 静态校验（空 / NUL / 绝对 / 盘符 / 反斜杠 / `..`） | `PATH_INVALID` / `PATH_ABSOLUTE` / `PATH_TRAVERSAL` |
| 5 | `skillDir.resolve(p).normalize()` 仍以 `skillDir` 为前缀 | `PATH_OUTSIDE_SKILL` |
| 6 | `toRealPath()` 后再判前缀，且 `isRegularFile` | `PATH_OUTSIDE_SKILL` / `RESOURCE_NOT_FOUND` / `NOT_REGULAR_FILE` |
| 7 | 读取（上限 + 1）→ 二进制 → 返回 | `RESOURCE_TOO_LARGE` / `BINARY_NOT_SUPPORTED` / `READ_FAILED` |

**「零读取」是可用用例证明的**：路径攻击用例的目标文件**根本不存在**——若实现「先读后判」，会先抛
`RESOURCE_NOT_FOUND` / `READ_FAILED`；实测全部落到第 4 步的路径类原因码，证明校验先于任何文件访问。

### 2.2 为什么第 5、6 步都要

第 5 步是纯字符串前缀判（挡 `..` 归一化后越界）；第 6 步跟随软链（挡「包内 `references/` 本身是指向 `/etc` 的软链」）。
只做前者的实现在「中间目录被替换成软链」时会静默读包外文件。两条各有专门用例：

- `symlinkedIntermediateDirectory_escapingPackage_isRejected`（目录软链逃逸）
- `symlinkedFile_escapingPackage_isRejected`（文件本身是软链）

### 2.3 为什么拒绝反斜杠

`references\debugging.md` 在 Linux 是**一个合法文件名**、在 Windows 是**两级目录**。允许它意味着同一次工具调用在两端
读到不同内容。只接受 `/`，语义唯一（`illegalRelativePaths_areRejectedBeforeAnyRead` 的
`assertReasonCode("references\\debugging.md", "PATH_INVALID")` 钉住）。

### 2.4 异常类型为什么分离

- `SkillResourceRejectedException` **继承** `SkillNotBoundException`：028 的既有捕获语义（按父类型收敛失败）不变；
- `SkillResourceTooLargeException` **不继承**它：超限说明「绑定是好的、文件也确实在包里」，伪装成「未绑定」会让上层给出
  错误修复建议（去建软链）。

父类型为此新增 `protected SkillNotBoundException(String)`。**只加一个 String 参数**——实测加
`(String, Throwable)` 会让子类 `super(msg, null)` 在编译期报「对 SkillNotBoundException 的引用不明确」
（与既有 `(String, String)` 的重载歧义）。这条踩坑已写进 tasks T004。

### 2.5 内置工具清单是多份硬编码

| 位置 | 内容 | 本规格动作 |
| --- | --- | --- |
| `ToolBeanScanStartupTest.BUILTIN_TOOLS`（boot 测试） | 全量内置清单 | 加 `load_skill_resource` |
| `ToolListCommand.BUILTIN_TOOLS`（cli 轻命令） | 静态清单 | **15 → 28**（补 021–050 期间漏登记的工具） |
| `ToolAuditArgumentMinimizer.RULES`（core） | 审计白名单 | 登记 `load-skill-resource` |
| `SableToolContractTest.OPTIONAL_PARAMETERS`（tool） | 契约三件套 | 加两条空列表（两参数必填） |
| `ToolAttributesClassificationTest.expectedParallel`（tool） | 并行分类 | 加 `load_skill_body` / `load_skill_resource` |

**CLI 静态清单此前停在 15 项是既有缺陷**：021–050 新增的 13 个工具都没登记，`sableos tool list` 的输出与真实注册表
长期不一致。本规格顺带补齐——这不是 050 引入的问题，但「新增工具要同步所有清单」是硬约束，只补一条会留下同类的 12 条。

### 2.6 为什么不改走全局文件白名单

全局 `WhitelistSandbox.FILE_READ` 是**按路径放行、不区分 Agent**。把 `.sableos/skills/` 加进去 =
未绑定该 Skill 的 Agent 也能 `read_file` 读到别人的包，直接击穿 028 的隔离目标。因此 `load_skill_resource` 与
`load_skill_body` 同样登记进 `ToolSandboxWiringTest.EXEMPTIONS`，理由写在豁免条目里。

## 3. 验收矩阵

### 3.1 US1 — 已绑定 Agent 读包内文档

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 已绑定读到 | `ContextLoaderSkillResourceTest.boundAgent_readsInsidePackage` | `skillName` / `relativePath` / `mediaType=text/markdown` / 正文 / 字节数逐项相等 |
| 非 md 资源 | `plainTextResource_usesTextPlain` | `mediaType=text/plain`，内容按 UTF-8 |
| 未绑定拒绝 | `unboundAgent_isRejected` | `SkillNotBoundException`，消息含 agent 与 skill |
| 断链拒绝 | `brokenLink_isRejected` | 软链删掉后仍拒绝 |
| 绑定越界 | `bindingOutsideSkillsRoot_isRejected` | 目标在 `skills/` 根外、结构完整也拒绝 |
| Skill 名非法 | `illegalSkillName_isRejected` | `../escape` 拒绝 |
| 工具层 | `SkillToolsTest.renderedOutputCarriesSourceAndNeverAbsolutePath` | 首行来源行；不含 `root.toString()` |
| 空文件 | `SkillToolsTest.emptyFileIsRenderedExplicitly` | `bytes=0` + 「（空文件）」 |
| 无上下文 | `SkillToolsTest.missingProfileContextFailsClearly` | `IllegalStateException` + 「当前无 Agent 上下文」 |
| 028 回归 | `SkillToolsTest.skillBodyBehaviourUnchanged` | 正文剥离 frontmatter、带 description |
| 整机 | `SkillResourceReadIT.boundAgent_readsResourceThroughTool` | 真实 `ToolExecutor` 读到正文、不含工作区绝对路径 |

### 3.2 US2 — 包外路径拒绝且零读取

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 10 种非法路径 | `illegalRelativePaths_areRejectedBeforeAnyRead`（参数化） | `..` / `../secret.md` / `references/../../secret.md` / `/etc/passwd` / `\references\…` / `C:/…` / `c:\…` / 含 NUL / 空白 / 空串，全部 `SkillResourceRejectedException` |
| 归一化后无害的 `..` | `traversalSegmentIsRejectedEvenWhenNormalizationWouldBeHarmless` | `references/../SKILL.md` 仍报 `PATH_TRAVERSAL`——不静默折叠，避免跨平台语义漂移 |
| 原因码互异 | `pathRejection_reasonCodesAreDistinct` | `PATH_TRAVERSAL` / `PATH_ABSOLUTE` / `PATH_INVALID` 各归各位 |
| 目录软链逃逸 | `symlinkedIntermediateDirectory_escapingPackage_isRejected` | `PATH_OUTSIDE_SKILL` |
| 文件软链逃逸 | `symlinkedFile_escapingPackage_isRejected` | `PATH_OUTSIDE_SKILL` |
| 目录目标 | `directoryTarget_isRejected` | `NOT_REGULAR_FILE` |
| 不存在 | `missingTarget_isRejected` | `RESOURCE_NOT_FOUND` |
| 工具层穿越 | `SkillResourceReadIT.traversalIsRejectedOnBoundAgent` | 结果含 `PATH_TRAVERSAL`、不含 Agent 正文 |
| 工具层绝对路径 | `SkillResourceReadIT.absolutePathIsRejectedOnBoundAgent` | 结果含 `PATH_ABSOLUTE` |

### 3.3 US3 — 字节上限与文本形态

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 恰好上限 | `exactlyAtLimit_isReadable` | `bytes == LIMIT`，内容完整 |
| 超一字节 | `oneByteOverLimit_isRejected` | 结构化字段 `relativePath` / `maxBytes`；消息含 `64 bytes` + 「未返回截断内容」 |
| 中文按字节 | `limitCountsBytesNotCharacters` | 22 个中文（66 字节）在 64 上限下拒绝 |
| 二进制 | `binaryContent_isRejected` | `BINARY_NOT_SUPPORTED` |
| NUL 在窗口外 | `nulBeyondSniffWindow_isTreatedAsText` | 先命中超限；放宽上限后能读到全长度——证明「超限判定在二进制判定之前」 |
| 空文件 | `emptyFile_isReadable` | `bytes=0`、`content=""` |
| `.` 归一化 | `dotSegments_areNormalized` | `./references/./debugging.md` → `references/debugging.md` |

### 3.4 装配与输出形态

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 默认值 | `SkillResourceConfigurationTest.defaultLimitIsApplied` | 262144 |
| kebab 绑定 | `kebabOverrideBinds` | `sableos.skills.resource.max-bytes=8` 生效 |
| 接线真通 | `loaderHonorsConfiguredLimit` | 生产 `ReactConfiguration.contextLoader` 装配后按 8 字节拒绝 |
| 非正失败 | `nonPositiveLimitFailsBinding` + `nonPositiveResourceLimit_failsAtConstruction` | 绑定期 / 构造期均失败，消息点名配置键 |
| 与 046 独立 | `ruleFileLimitAndResourceLimitAreIndependent` | 1 MiB 规则上限与 16 字节资源上限各管各的 |
| 旧构造器默认 | `legacyConstructor_usesDefaultResourceLimit` | 五参构造器 → 256 KiB |
| 与 028 互不干扰 | `skillBodyAndResource_areIndependent` | `SKILL.md` 既能作正文（剥离 frontmatter）也能作资源（含原文） |
| 不回显绝对路径 | `result_neverExposesAbsolutePath` | 返回值不含临时根 |

### 3.5 审计与整机

| 场景 | 用例 | 断言 |
| --- | --- | --- |
| 落库形态 | `SkillResourceReadIT.invocationIsAuditedWithPathKept` | `minimized=true`、`operation=load-skill-resource`、`skillName` + `path` 原样、`paramsHash` 非空 |
| 失败也落库 | `SkillResourceReadIT.rejectionIsAlsoAudited` | `success=false`，`result_json` 不含正文 |
| 未绑定整机 | `SkillResourceReadIT.unboundAgent_isRejected` | 结果含「未绑定该 Skill」、不含正文 |

## 4. 测试计数

| 套件 | 数量 | 说明 |
| --- | --- | --- |
| `ContextLoaderSkillResourceTest`（core） | 34 | 新增 |
| `SkillToolsTest`（tool） | 6 | 新增 |
| `SkillResourceReadIT`（boot） | 6 | 新增，真实 `ToolExecutor` + 真 SQLite |
| `SkillResourceConfigurationTest`（boot） | 5 | 新增 |
| 合计新增用例方法 | **51** | — |
| `SableToolContractTest` 参数化增量 | +4 | 该类的两条 `@ParameterizedTest` 对**每个已注册工具**各跑一次；注册 `SkillTools` 后多出 2 个工具 × 2 条 = 4 次调用 |
| 其它既有用例 | +0 条数 | `ToolBeanScanStartupTest` / `ToolAuditArgumentMinimizerTest` / `ToolAttributesClassificationTest` 只加清单条目与断言，方法数不变；`ContextRuleFilesConfigurationTest` / `ToolSandboxWiringTest` 仅改装配参数与豁免表 |

## 5. 命令与结果

```text
mvn spotless:apply                       → 无差异
mvn -q -B verify -Dowasp.skip=true       → BUILD SUCCESS（全部 10 个模块）
```

| 指标 | 数值 |
| --- | --- |
| Surefire（`*/target/surefire-reports/TEST-*.xml` 的 `tests` 属性汇总，279 个文件） | **1956**，0 失败、0 错误、skipped 1 |
| Failsafe（`*/target/failsafe-reports/TEST-*.xml`，2 个文件） | **8**，0 失败 |
| 基线（任务书给定，本分支 `9f7d560`） | Surefire 1901 + Failsafe 8 |
| 净增 | **+55** = 4 个新测试类的 **51** 条 + `SableToolContractTest` 因注册 `SkillTools` 而多跑的 **4** 次参数化调用 |

> 计数口径：按 `TEST-*.xml` 的 `tests` 属性汇总，**不读 `.txt`**（`@Nested` 类在外层 `.txt` 摘要写 `Tests run: 0`，
> 2026-12-08 实测差 58 项）。
>
> skipped 1 是 `ArtifactRetentionPostgresIT` 在没有 PostgreSQL 时 `assumeTrue` 跳过，与 046 起的既有状态一致。

## 6. 与既有约束的对齐

| 约束 | 落实 |
| --- | --- |
| JDK 21 + Boot 3.x | 未新增依赖、未新增模块、未使用非 21 特性 |
| 自实现 ReAct / 禁用自动 tool 执行 | 工具仍由 `ReActLoop` + `ToolExecutor` 调度，未触碰 |
| 禁止 `synchronized` 包阻塞调用 | 本特性无锁、无共享可变状态；`ContextLoader` 每次现读、字段全 `final` |
| 跨线程 `RuntimeContextSnapshot` / 禁止第二个 `TaskDecorator` | 本特性不新增任何上下文载体；Agent 名仍读既有 `ProfileContext`（普通 `ThreadLocal`） |
| CRLF 净化字面形态 | 两个新异常类的 `safe()` 均为 `replaceAll("[\r\n]", "_")` |
| Flyway 双轨唯一权威 | 零迁移；最高仍为 V20 |
| 审计 day one | 经既有 `ToolExecutor` 落 `tool_invocations`；048 最小化保留 `skillName` + `path` |
| 前端 / `static/admin/**` | 本特性零前端改动，未触碰构建产物 |
| 模块依赖方向 | 校验全在 `sableos-core`，`sableos-tool` 只消费；`ArchitectureTest` 全绿 |

## 7. 已知边界与遗留

1. **只支持文本**。前 8 KiB 含 NUL 即判二进制并拒绝；纯 UTF-8 但不含 NUL 的「怪文件」会被当文本读——可接受（它确实是文本）。
   NUL 出现在窗口之后的二进制文件会被读成含 `\0` 的字符串，由模型侧自担。选 8 KiB 是与 Git 文本判定同一口径的取舍。
2. **`BINARY_SNIFF_BYTES` 是常量而非配置**。它是判定口径而非容量界，不随部署变化；真要调整属于产品决策，不做成键。
3. **`mediaType` 只按扩展名分两档**（`.md` / `.markdown` → `text/markdown`，其余 `text/plain`），不做内容嗅探。
   它只用于来源行展示与后续可能的渲染提示，不参与任何判定。
4. **超限时整次调用失败、不返回截断**。模型想读大文件的某段落时，本能力不提供分页（那是 `read_file` 的 `offset` / `limit` 的事）。
   是否给 Skill 资源也加 `offset` 由实际使用反馈决定，本规格不做。
5. **`ToolListCommand` 的静态清单与真实注册表仍有漂移风险**：两边都是手写、没有自动对齐的测试。本规格把 050 之前漏登记
   的 13 项补齐（15 → 28），但**没有**加「CLI 静态清单 == 注册表全量」的自动断言——那需要 cli 模块能拿到装配后的注册表
   （要起 Spring，与「轻命令零 Spring 秒回」的设计冲突）。这属于既有架构取舍，登记为遗留，不在本规格内解决。
6. **软连接依赖平台支持**。Windows 上建软链需开发者模式或管理员；测试环境已具备（本机 `Files.createSymbolicLink` 实测可用）。
   不可用平台沿用 028 的做法：测试内建链、失败即失败，不静默跳过——跳过会让这条安全能力在 CI 上失去证据。
7. **报告原文未入库**。本批待办段落只存在于协调者分支的 `9f7d560`，本工作区基于 `main@05b4e5f` 不含该段落；
   验收以任务下发的内联原文为准，`docs/reports/SableOS-阶段一待办与-PRD-核查.md` 的勾选由协调者统一处理（未改动该文件）。
