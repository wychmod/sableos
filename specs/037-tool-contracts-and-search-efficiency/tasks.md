# Tasks — 工具契约与搜索效率（037-tool-contracts-and-search-efficiency）

**Status**: 全部完成（T016 人工验收除外）

> 按 [spec.md](./spec.md) 的 FR-001 ~ FR-012 拆分。四个用户故事全部集中在 `sableos-tool` 的 `FileTools` 与其测试，
> 因此**不宜并行**——同一文件被四处修改。按 US1 → US2 → US3 → US4 串行推进，每步可独立验证。

## 1. 开工与依赖（H0）

- [x] T001 核对基线：`FileTools` 的 `write_file` / `edit_file` / `multi_edit` 当前描述与参数；`SableToolContractTest` 的遍历方式；`grep` 的 `appendMatches` 与 `MAX_MATCHES`；`glob` 的 `Files.walk`；`ToolConfiguration` 如何构造 `FileTools`（注入点）。确认**无新增 Flyway 迁移**、**无新增第三方依赖**。

## 2. US1 — 工具描述说清使用场景（P1，FR-001）

- [x] T002 [US1] 改写三个写类工具的模型可见描述：
  - `write_file`：新建文件、或需要整文件覆盖时用；已存在文件的单处修改不要用它。
  - `edit_file`：已有文件里定位一处做精确替换。
  - `multi_edit`：同一文件内多处精确替换，一次提交。
- [x] T003 [US1] 测试：断言注册后的描述包含上述场景关键词（避免后续被改回模糊表述）。

## 3. US2 — 契约测试验到行为（P2，FR-002 ~ FR-005）

- [x] T004 [US2] 扩展 `SableToolContractTest`：从运行时注册的 `inputSchema` 解析 `required`，与各工具声明的必填参数交叉核对（文件工具优先）。
- [x] T005 [US2] 补可选参数默认值断言：至少 `read_file` 的 `offset`（缺省从第 1 行）与 `limit`（缺省 / 超上限 2000）。
- [x] T006 [US2] 补错误反馈断言：缺必填参数、参数类型错误时的返回应可定位，不是空结果或裸异常。
- [x] T007 [US2] 补「无命中」与「执行失败」的语义区分断言（搜索类工具）。

## 4. US3 — `grep` 逐行读取（P3，FR-006 ~ FR-008）

- [x] T008 [US3] `appendMatches` 改为 `BufferedReader` 逐行读取 + 逐行正则匹配，保持输出格式 `file:line:content` 不变。
- [x] T009 [US3] 保持 200 条上限语义：恰好 200 条不提示截断；确认第 201 条有效命后才提示。
- [x] T010 [US3] 单文件解码失败时**丢弃该文件已收集的命中**（不能返回半截），继续搜索其它文件。
- [x] T011 [US3] 测试：大文件、恰好 200 条、超过 200 条、前段命中后段非法 UTF-8 四种情形。

## 5. US4 — 可配置的目录排除（P4，FR-009 ~ FR-012）

- [x] T012 [US4] 新增配置项（`application.yaml`，默认空 = 不排除），`ToolConfiguration` 注入 `FileTools`；`grep` 与 `glob` 共用同一套排除口径。
- [x] T013 [US4] 在 **`Files.walk` 进入匹配子目录前**跳过（用 `FileVisitor` 的 `preVisitDirectory` 或 `walk` + 路径段判定），不要先遍历再过滤。
- [x] T014 [US4] 结果中说明本次使用的排除规则；仅排除子树有匹配时给出「当前范围内无匹配 + 排除说明」。
- [x] T015 [US4] 测试：空配置行为不变（回归）、显式排除两工具一致跳过、未排除目录命中照常、仅排除子树有匹配时的提示。

## 6. 验收与文档

- [ ] T016 [人工验收 · 改前基线与改后核对](#61-t016-人工验收--改前基线与改后核对)。记录 Git 基线后修改、查差异并运行目标测试，按 `runId` 核对实际执行，并区分试跑记录。
- [x] T017 全量 `mvn -B clean verify` 全绿；无新增依赖；`ToolAttributesClassificationTest` 与 `ToolSandboxWiringTest` 仍通过。
- [x] T018 更新 `docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.8 / §6.9 的勾选与落点，`spec.md` 状态改为 Implemented，`AGENTS.md` §10 补索引。

### 6.1 T016 人工验收 · 改前基线与改后核对

> 端到端人工验收，待执行。验证一处真实修改、目标测试，以及已有用户改动的保留情况。 [课件参考](https://aicodex.cc/student/lesson/4458d103-211a-4379-9cd1-7f397dcf6ecc)

**准备。** 使用隔离的练习仓库。选一个已跟踪的目标文件和能验证它的目标测试，在另一份已跟踪文件（例如 `notes/baseline.txt`）里预先留一处未暂存改动，作为模拟的用户改动。使用现有获准的 `shell` 调用 Git 和测试命令，前后都在同一工作目录核对。

1. **改前记录基线。** 提交修改任务前，保存 `git status --short`、`git diff --` 和 `git diff --staged --` 的结果。记录预留文件的具体差异，作为后续核对依据。
2. **修改后核对范围。** 给 Agent 指定目标文件、预期修改和目标测试。Agent 修改后先查 `git status --short`，再查目标路径的 `git diff -- <目标路径>`。记录本次修改运行的 `runId`，从运行审计核对写入发生的工具调用及执行模式。
3. **测试后复查。** 记录目标测试的执行结果，再次运行与基线相同的三条 Git 查询。逐项核对新增差异、预留文件的差异及暂存区。若状态里出现 `??`，单独检查对应新文件是否属于预期范围。

**通过条件。** 目标文件的差异符合要求，目标测试实际运行并通过。预留文件的差异与基线一致，暂存区与基线一致，验证过程没有留下额外文件。运行审计与磁盘差异能相互核对。若对照试跑，使用独立 `runId` 记录 `SIMULATED` 或 `SKIPPED`，并核对相应模拟动作前后的工作树一致。

[现有命令工具](../../sableos-tool/src/main/java/com/sableos/tool/builtin/ShellTools.java#L64) · [运行审计](../../sableos-web/src/main/java/com/sableos/web/api/RunApiController.java#L186) · [执行模式](../../sableos-core/src/main/java/com/sableos/core/tool/ToolExecutionMode.java#L4)
