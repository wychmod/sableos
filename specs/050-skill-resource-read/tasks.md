# Tasks — 按当前 Agent 的 Skill 绑定读取包内参考资料（050-skill-resource-read）

**Status**: 全部实现，全量门禁绿

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-017 拆分。顺序固定为 **core 端口 → 装配 → 工具 → 清单同步 → 测试 → 验收**：
> 先有端口才能写工具，先有工具才需要同步清单；清单不同步会让 `mvn verify` 在别的模块红，最终验收会拿不到干净的基线。

## 1. 开工与基线（H0）

- [x] T001 核对基线：工作区 `main@05b4e5f`（协调者分支多出的 `9f7d560` 只改待办报告，不影响代码）。
      确认 `ContextLoader.readBoundSkillBody`（028）的校验顺序、`BoundSkillContent` / `SkillNotBoundException` 形态、
      `ToolSandboxWiringTest.EXEMPTIONS` 现有 14 条、`ToolAuditArgumentMinimizer` 的白名单登记方式与
      `ToolBeanScanStartupTest.BUILTIN_TOOLS` 全量清单；确认**无新增迁移**、**无新增依赖**。
      基线测试数：Surefire 1901 + Failsafe 8。

## 2. core 端口（US1 ~ US3，FR-001 ~ FR-011）

- [x] T002 `sableos-core/.../skill/BoundSkillResource.java`（新）：`skillName` / `relativePath` / `mediaType` /
      `content` / `bytes` 五分量记录，javadoc 写明「只带包内相对路径、不带真实绝对路径」的理由。
- [x] T003 `sableos-core/.../skill/SkillResourceRejectedException.java`（新）：继承 `SkillNotBoundException`，
      两个构造器（绑定类走父文案、路径类带 `relativePath` + `reasonCode` + `detail`）；`safe()` 保持
      `replaceAll("[\r\n]", "_")` 字面形态。
- [x] T004 `sableos-core/.../skill/SkillNotBoundException.java`（改）：新增 `protected SkillNotBoundException(String)`。
      **只加一个 String 构造器**——加 `(String, Throwable)` 会让子类 `super(msg, null)` 产生重载歧义（实测编译失败）。
- [x] T005 `sableos-core/.../skill/SkillResourceTooLargeException.java`（新）：`relativePath` + `maxBytes`，消息含
      两者并声明「未返回截断内容」；`REASON_CODE = RESOURCE_TOO_LARGE`。
- [x] T006 `ContextLoader`（改）：
  - 新增常量 `DEFAULT_MAX_SKILL_RESOURCE_BYTES = 256 * 1024`、`BINARY_SNIFF_BYTES = 8 * 1024`；
    路径字符口径常量（NUL / `/` / `\` / 盘符 / `.` / `..` / `../`）——P3C `UndefineMagicConstantRule` 要求。
  - 新增六参构造器（`maxRuleFileBytes` + `maxSkillResourceBytes`），旧三参 / 五参构造器委托到它；
    两个上限各自校验非正与 `Integer.MAX_VALUE`。
  - 新增 `readBoundSkillResource`：七步顺序见 plan §关键设计 1。
  - 新增私有辅助 `normalizeResourcePath` / `readBoundedSkillResource` / `looksBinary` / `mediaTypeOf`。
- [x] T007 `ContextLoader.maxSkillResourceBytes()` 访问器（供装配与测试复用同一口径）。

## 3. 装配（FR-007、FR-011）

- [x] T008 `sableos-boot/.../skill/SkillResourceProperties.java`（新）：`@ConfigurationProperties("sableos.skills")`，
      嵌套 `Resource(maxBytes)`，`@DefaultValue("262144")`；紧凑构造器校验非正与 `>= Integer.MAX_VALUE`。
- [x] T009 `ReactConfiguration`（改）：`@EnableConfigurationProperties(SkillResourceProperties.class)`；
      `contextLoader` 三个参数，把 `maxResourceBytes()` 传给六参构造器。
- [x] T010 `application.yaml`（改）：新增 `sableos.skills.resource.max-bytes: 262144` 与注释，
      说明与 `sableos.context.rules.max-file-bytes` 是两个独立的界。

## 4. 工具（FR-012 ~ FR-014）

- [x] T011 `SkillTools.loadSkillResource`（新方法）：`@Tool(name="load_skill_resource")`，
      参数 `skillName` + `path`（都必填），`@ToolAttributes(readOnly, parallelizable, READ_ONLY)`；
      结果首行 `[skill=… path=… type=… bytes=…]`；空文件追加「（空文件）」；无 Profile 上下文抛
      `IllegalStateException`。

## 5. 清单与豁免同步（FR-014 ~ FR-016）

- [x] T012 `ToolSandboxWiringTest.EXEMPTIONS`：新增 `SkillTools.loadSkillResource(String, String)` 条目，
      理由与 `load_skill_body` 同源并写清「为什么不能改走全局 FILE_READ 白名单」。
- [x] T013 `ToolAuditArgumentMinimizer.RULES`：`load_skill_resource → load-skill-resource`，
      保留 `skillName` + `path`。
- [x] T014 `ToolBeanScanStartupTest.BUILTIN_TOOLS` 加 `load_skill_resource`。
- [x] T015 `ToolListCommand.BUILTIN_TOOLS` 从 15 项补齐到 28 项（含 `load_skill_resource`），
      javadoc 计数从「15 个」改为「28 个」——此前 CLI 输出与真实注册表长期不一致，属既有缺陷，顺带收口。
- [x] T016 `ToolAttributesClassificationTest`：注册 `SkillTools`（mock 的 `ContextLoader`），
      `expectedParallel` 加 `load_skill_body` / `load_skill_resource` 两条（此前根本没覆盖 Skill 工具）。
- [x] T017 `SableToolContractTest`：`registry()` 注册 `SkillTools`，`OPTIONAL_PARAMETERS` 加两条空列表
      （两参数都必填）。
- [x] T018 `ToolAuditArgumentMinimizerTest.allBuiltinToolsHaveExplicitRules` 补 `load_skill_resource`。
- [x] T019 `ContextRuleFilesConfigurationTest`：`productionLoader` 补第三个参数
      （新建 `SkillResourceProperties` 默认实例），否则该用例编译失败。

## 6. 测试（US1 ~ US3）

- [x] T020 `sableos-core/.../context/ContextLoaderSkillResourceTest.java`（新，33 条）：
  - 绑定隔离 6 条（已绑定读到 / text/plain / 未绑定 / 断链 / 绑定越界 / Skill 名非法）；
  - 路径攻击 10 条参数化 + 3 条（原因码互异 / 中间目录软链 / 文件软链）+ 目录 / 不存在各 1 条；
  - 内容边界 7 条（恰好上限 / 超一字节 / 中文按字节 / 二进制 / NUL 在窗口外 / 空文件 / `.` 段归一化）；
  - 输出形态与装配 6 条（不含绝对路径 / 非正上限 / 旧五参默认 / 与 028 互不干扰 / 上限随装配生效）。
- [x] T021 `sableos-tool/.../builtin/SkillToolsTest.java`（新，6 条）：来源行 / 空文件 / text/plain /
  无上下文 / 未绑定透传 `SkillNotBoundException` / `load_skill_body` 回归。
- [x] T022 `sableos-boot/.../SkillResourceReadIT.java`（新，6 条）：真实 `ToolExecutor` + 真 SQLite。
  已绑定读成功 / 未绑定拒绝 / `..` 拒绝 / 绝对路径拒绝 / 审计最小化保留 `skillName` + `path` /
  拒绝路径也落审计且不含正文。**不打 `@Tag("integration")`**（无需外部 key）。
- [x] T023 `sableos-boot/.../react/SkillResourceConfigurationTest.java`（新，5 条）：默认值 / kebab 绑定 /
  接线生效 / 非正失败 / 与 046 规则文件上限互不影响。

## 7. 质量门禁与验收

- [x] T024 `mvn spotless:apply` 后 `mvn -q -B verify -Dowasp.skip=true` 全绿。
- [x] T025 测试计数按 `target/surefire-reports/TEST-*.xml` 的 `tests` 属性统计（不读 `.txt`，`@Nested` 会漏计）：
      **Surefire 1955 + Failsafe 8，0 失败，skipped 1**。相对基线 1901 净增 **54**，与本规格新增用例数一致。
- [x] T026 产出 `acceptance-report.md`：结论、用例数、命令与结果、已知边界。

## 依赖与顺序说明

- T002–T007 必须先于 T008–T011（端口先于装配与工具）。
- T012–T019 必须与 T011 同批完成——清单类用例分散在 core / tool / boot / cli 四个模块，
  漏一处 `mvn verify` 就会在**别的模块**红，定位成本高。
- T020–T023 可在实现完成后并行补齐。
- T024 必须全仓库跑（不能只跑改动的模块）：清单类红点恰恰出现在没改动源码的模块。
