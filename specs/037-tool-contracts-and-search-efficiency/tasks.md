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

- [ ] T016 [P1] [人工验收 · 改前基线与改后核对](#61-t016-人工验收--改前基线与改后核对)。验收已跟踪文件的修改、新文件的写读跑验、同一目标测试先失败后通过，以及文件和测试命令的逐次审批。按 `runId` 核对实际执行，并区分试跑记录。
- [x] T017 全量 `mvn -B clean verify` 全绿；无新增依赖；`ToolAttributesClassificationTest` 与 `ToolSandboxWiringTest` 仍通过。
- [x] T018 更新 `docs/reports/SableOS-阶段一待办与-PRD-核查.md` §6.8 / §6.9 的勾选与落点，`spec.md` 状态改为 Implemented，`AGENTS.md` §10 补索引。

### 6.1 T016 人工验收 · 改前基线与改后核对

> 端到端人工验收，待执行。核对真实写入、目标测试及已有用户改动的保留情况。 [查看 Git 状态与差异](https://aicodex.cc/student/lesson/4458d103-211a-4379-9cd1-7f397dcf6ecc) · [实战：写、读、跑、验](https://aicodex.cc/student/lesson/6bfba426-ba1e-4d96-9684-f212147467d9)

#### 已跟踪文件的修改

**准备。** 使用隔离的练习仓库。选一个已跟踪的目标文件和能验证它的目标测试，在另一份已跟踪文件（例如 `notes/baseline.txt`）里预先留一处未暂存改动，作为模拟的用户改动。使用现有获准的 `shell` 调用 Git 和测试命令，前后都在同一工作目录核对。

1. **改前记录基线。** 提交修改任务前，保存 `git status --short`、`git diff --` 和 `git diff --staged --` 的结果。记录预留文件的具体差异，作为后续核对依据。
2. **修改后核对范围。** 给 Agent 指定目标文件、预期修改和目标测试。Agent 修改后先查 `git status --short`，再查目标路径的 `git diff -- <目标路径>`。记录本次修改运行的 `runId`，从运行审计核对写入发生的工具调用及执行模式。
3. **测试后复查。** 记录目标测试的执行结果，再次运行与基线相同的三条 Git 查询。逐项核对新增差异、预留文件的差异及暂存区。若状态里出现 `??`，单独检查对应新文件是否属于预期范围。

**通过条件。** 目标文件的差异符合要求，目标测试实际运行并通过。预留文件的差异与基线一致，暂存区与基线一致，验证过程没有留下额外文件。运行审计与磁盘差异能相互核对。若对照试跑，使用独立 `runId` 记录 `SIMULATED` 或 `SKIPPED`，并核对相应模拟动作前后的工作树一致。

#### 新文件的写、读、跑、验

1. 在隔离的练习仓库记录改前 Git 基线，确认待创建的实现文件和测试文件均不存在。让 Agent 用 `write_file` 创建两份文件，例如一个加法函数和一条 `add(2, 3)` 等于 `5` 的测试。
2. 用 `read_file` 读取新建测试，再用 `edit_file` 把断言改为 `add(10, 20)` 等于 `30`。回读两个文件，确认测试确实调用了加法函数，且本次编辑只改了断言。
3. 用获准的 `shell` 运行指定测试，核对测试实际执行并通过。用 `git status --short` 对照基线，确认本次只新增两个预期的 `??` 路径。普通 `git diff` 不显示未跟踪文件的内容，因此以回读结果核对内容。检查已有改动和暂存区仍与基线一致。

#### 同一条目标测试先失败后通过

1. 在隔离的练习仓库准备一个故意写错的实现，例如把 `add` 写成 `a - b`。用获准的 `shell` 跑断言 `add(10, 20)` 等于 `30` 的目标测试，记录命令、退出状态和断言输出。确认测试实际运行，并报告期望 `30`、实际 `-10`。
2. 用 `edit_file` 把实现改为 `a + b`，用相同命令再跑一次。确认同一条测试通过，核对最终实现差异及测试文件内容，确认两次运行之间只修正了实现。

#### 批准创建后拒绝编辑

1. 在隔离的练习仓库使用支持审批的交互运行。确认 `write_file` 与 `edit_file` 已获工具授权，且都在审批策略里。选一个不存在的目标文件，记录 Git 基线。
2. 让 Agent 用 `write_file` 创建目标文件。等审批出现时确认文件尚未创建，再批准。回读文件核对内容，并记录此时的 `git status --short` 作为拒绝编辑前的基线。
3. 让 Agent 用 `edit_file` 修改该文件，在审批提示中拒绝。确认拒绝结果回到 Agent，回读内容和 Git 状态均与批准创建后相同。按各步 `runId` 核对创建为 `REAL`、拒绝的编辑为 `DENIED`，并确认该编辑没有对应的真实执行。
4. 用独立运行对照规则拒绝。保留 `edit_file` 的 Profile 声明和审批配置，将它从本次运行的直调授权移除，在隔离环境通过固定的模型响应提交相同调用。按 `runId` 核对该调用未发起审批，工具结果和 `DENIED` 审计都包含 `RUN_GRANT_DENIED`。人工拒绝那一轮应有审批记录，工具结果应说明「审批已拒绝」。两轮的目标文件都应保持批准创建后的内容。

#### 同一轮的两次写入分别审批

1. 在隔离仓库的 Web 交互运行中，给已获授权且需要审批的 `write_file` 准备两个不存在的目标路径。用固定模型响应在同一轮提出两次写入。
2. 批准第一项，确认第一份文件已写入。等待第二项的独立审批，确认第二份文件尚未创建，然后拒绝该请求。
3. 按同一 `runId` 对照两条审批记录的 `requestId` 和 `toolCallId`。核对第一项只有一次真实执行（`REAL`），恢复后没有再次写入。第二项为 `DENIED`，其目标文件仍不存在。

#### 文件修改和运行测试分别审批

1. 在同一次 Web 交互运行中，用 `edit_file` 修改目标测试，再用获准的 `shell` 只运行该测试。确认 `edit_file` 和 `shell` 都在审批清单中，测试命令也在允许范围内。
2. 批准编辑并回读测试文件。等 `shell` 出现独立审批时，通过测试进程的启动记录或测试替身确认进程尚未启动，再批准命令。
3. 核对指定测试实际启动并通过。按同一 `runId` 查编辑和命令各自的审批与工具调用记录，用命令输出确认测试结果。

各补充场景都用运行审计核对关键工具调用。若分多条消息操作，在同一会话记录各步的 `runId`，分别回查执行和审批结果。

[工具执行为什么需要权限检查](https://aicodex.cc/student/lesson/3abe6428-8fc6-413f-823a-0a196a9e5085) · [Permission Guard 接入与权限解析](https://aicodex.cc/student/lesson/7e426e83-ef81-4c61-b8db-9c50f47c3147) · [实战：验证允许、询问与拒绝](https://aicodex.cc/student/lesson/a1e05b0c-ee25-400f-9ca5-9f7a1d1f8fa7)

[现有命令工具](../../sableos-tool/src/main/java/com/sableos/tool/builtin/ShellTools.java#L64) · [运行审计](../../sableos-web/src/main/java/com/sableos/web/api/RunApiController.java#L186) · [执行模式](../../sableos-core/src/main/java/com/sableos/core/tool/ToolExecutionMode.java#L4)
