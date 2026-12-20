# 061 单机 P1 验收报告

> 2026-12-20。基线 `v0.2.0`（`a1a40bd`），分支 `codex/p1-single-node`，工作树 `C:\Users\Administrator.SY-202401060959\.codex\worktrees\p1-single-node\sableos`。未覆盖标签、未发布新版本、未改写原工作区 `D:\idea\sableos` 或宪章 `.specify/memory/constitution.md`。
>
> 本报告严格区分三类结论：**本地实测通过**、**离线脚本模型机制复核**、**仍缺外部资源未完成**。

## 1. 本地实测通过

| 任务 | 范围与改动 | 可复核证据 |
| --- | --- | --- |
| T001 (FR-001) | SQLite 发行配置（`transaction_mode=IMMEDIATE` + `WAL` + `busy_timeout=5000`）写锁竞争、回滚重读与 5 次重试上限；显式新会话单次插入与 SQLite `ReentrantLock` | `JpaSessionTodoStoreTest`、`JpaSessionTodoRetryTest`、`JpaSessionManagerConflictTest` 随全量构建全绿 |
| T002 (FR-002 / SC-001) | PostgreSQL 16 空库迁至 V22，保留策略实跑与中断删除重启幂等对账；`.github/workflows/ci.yml` 增加 `postgres:16` service；`examples/quickstart/stability.py` 4 小时稳定性脚本 | `ArtifactRetentionPostgresIT` **2/2 通过（0 skipped）**，新鲜库 `p1fix20261220203629`；4 小时对照见第 2 节 |
| T004 (FR-004) | `server.address` 默认绑定 `127.0.0.1`（显式 `SERVER_ADDRESS` 覆盖）；管理台新增 `/admin/hooks` 与 `/admin/operations`（审计 `runId` 可直达）；`vite` 升至 `6.4.6` 修复严重漏洞 `GHSA-p4f5-76q4-ffq7`；产出 [Boot 4 迁移与抑制撤销清单](./boot4-migration-checklist.md)；对齐 `README.md`、`docs/TechnicalSolution.md`、`examples/quickstart/README.md` | 未传 `SERVER_ADDRESS` 实测监听仅 `['127.0.0.1']`；`/api/v1/hooks` 鉴权实测 `401 / 403 / 200`；`npm ci && npm run build` 产线 `npm audit --omit=dev` **0 vulnerabilities**（开发期残留 3 moderate：`minimatch` / `vue-tsc`）；浏览器实测全通过（见第 4 节） |
| T005 (SC-002) | **本轮额外发现并修复真实缺陷**：`SuspendedRunState.snapshot(null)` 此前把未设置显式授权覆盖的运行拍成空 `ToolGrantSnapshot`，导致普通 Web 交互运行在首次审批恢复后所有后续工具均被误拒 `RUN_GRANT_DENIED`；已改为返回 `null` 并补回归测试 `SuspendedRunStateTest` | `mvn -B clean verify`（含 PostgreSQL 16，`TEST-*.xml` 汇总口径）：Surefire **329 文件 / 2,335 项** + Failsafe **2 文件 / 8 项** = **2,343 项通过，0 失败，0 错误，0 跳过**；`examples/quickstart/verify.py` **PASS**（`OpenAPI paths=85`、`2 sessions / 2 llm_calls / 1 tool_invocations`） |

## 2. 4 小时单机稳定性与性能实测对照

执行脚本：`examples/quickstart/stability.py`（10 个 Agent、100 并发新建会话、每分钟一轮串行运行共 241 轮、14,400 秒、本地 `mock` Provider + SQLite WAL）。原始文件位于工作树外 `validation/` 目录。

| 指标 | v0.2.0 基线 (`soak.jsonl`) | 061 优化内核 (`soak061.jsonl`) | 复测 (`speed2.jsonl`) | 结论 |
| --- | --- | --- | --- | --- |
| 运行时长 / 轮次 | 14,400 s / 241 轮 | 14,400 s / 241 轮 | 单轮复测 | 通过（4 小时完整收敛） |
| 审计行数 `[sessions, llm_calls, tool_invocations]` | `[2520, 5040, 2520]` | `[2520, 5040, 2520]` | `[120, 240, 120]` | 一致无丢失 |
| 100 并发创建 P50 / P99 / max | 440.98 / **895.81** / 993.36 ms | 84.77 / **145.43** / 145.81 ms | 87.13 / **148.30** / 148.41 ms | **PASS**（P99 < 200 ms） |
| 串行单次运行 P50 / P99 / max | 25.25 / 145.55 / 232.98 ms | 25.01 / 136.86 / 194.08 ms | 40.12 / 72.38 / 72.38 ms | 73.2% < 50 ms（`allSequentialRunsUnder50=false`） |

> 说明：`sequentialRunMs` 是端到端单次请求耗时，包含 **2 次 mock 模型调用 + 1 次 `save_memory` 落盘 + SQLite WAL 写入**，并非纯网络转发开销；本报告按实测值如实标注，不将其表述为所有样本均低于 50 ms。

## 3. 离线脚本模型机制复核（T003 / FR-003）

以下验证在隔离目录使用本地脚本 OpenAI 兼容端点与重建后的 `kernel061-final.jar` 实跑完成，证明**运行时控制面、审计、审批与持久化机制**正确，但不替代真实大模型的行为质量验收：

- **固定评测集 `evals/suite-001/questions.yaml`（`suite-001@2`，共 6 题）**：新增 `read-file-defaults`、`default-loopback-address`、`parent-pom-modules` 三道只读题并对齐 `sampleVersion` 哈希前缀；`validation/run_eval_offline.py` 基线与 `--baseline` 对照两轮均 **6/6 PASSED、0 failed、0 errored、0 violations、退步 0**（三道新题零 `SAMPLE_VERSION_MISMATCH` 提示）。
- **036 T014（重启续做）**：会话 `web:p1-admin:local-probe:d422ea42-66dd-48c0-8750-43752b5c76db` 写入 `[completed, in_progress]` → 停服重启 → `read_todos` 读回原状态并推进至 `[completed, completed]`。
- **037 T016（六组场景 + 规则拒绝，来源 `validation/p1-scenarios-report.json`）**：

| 场景 | runId | 核心断言结果 |
| --- | --- | --- |
| `TRACK`（改已跟踪文件并跑测） | `run_38c60e4199172da2f7469255df07ebae` | `notes.txt` 未暂存基线保留、暂存区未变、`calc.py` 更新、`PASS-CALC`，5 次 `REAL` |
| `NEWTWO`（新文件写读改跑） | `run_d4ad4cbc188f1819a5ac6de01f9001ae` | 仅新增 `plus.py`、`test_plus.py`、`PASS-PLUS`，7 次 `REAL` |
| `FIX`（同测先败后过） | `run_0490e73983d4a8b48c595da8cc0a77b3` | 首轮 `exitCode=1` 报告 `expected 30 got -10`，修正后 `PASS-FIX` |
| `REJECT`（批建拒改） | `run_7ea8a4533486e1e6f43318992d102bcf` | `write_file` 审批前不存在、批准后 `REAL`；`read_file` 正常恢复执行；`edit_file` 拒绝后 `DENIED` 且原文不变（两项独立 `requestId`） |
| `DENYRULE`（未声明工具直接拒绝） | `run_8fbd8f7339462c83e7d1f70fedb9f565` | 零审批弹窗，`DENIED:PROFILE_NOT_DECLARED`，`hold.txt` 未变（独立 Web `StartRunRequest` 无单次 `toolGrant` 覆盖入口，`RUN_GRANT_DENIED` 由 `ToolAuthorizationServiceTest` / `ToolExecutorApprovalTest` 覆盖） |
| `TWO`（同轮两次写入分别审批） | `run_7ad3a4a7a727773c6e75a6c403f61025` | 两条不同 `requestId` 与 `toolCallId`；第一项仅 1 次 `REAL` 无重放，第二项 `DENIED` 且 `two.txt` 未创建 |
| `EDITTEST`（改测与跑测分别审批） | `run_e85d5add304a1e8402ef15cc74fa6071` | `edit_file` 批准后修改生效；`shell` 审批前 `et.marker` 不存在；批准后运行通过 `PASS-ET` |

## 4. 管理台与 036 T013 浏览器实测

通过真实浏览器访问本地回环实例 `http://127.0.0.1:14950/admin/`，零 `HTTP >= 400` 报错：

1. **审计 → 运行详情**：`/admin/audit` 查询会话后点击 `run_1180e19d1aba56dabbb4e60450528daf` 进入 `/admin/operations?runId=...`，四个面板（`恢复校验` / `模型费用` / `委派工单` / `Hook 执行`）与只读提示均正常渲染；中英文切换正常（注：英文模式下部分后端返回的次要说明文案及 `<title>` 仍为中文，已记录为非阻塞打磨项）。
2. **Hook 规则（`/admin/hooks`）**：空态正确；新建规则默认未启用；切换 `RUN_END` + `NOTIFY_CHANNEL` 显示必选外发确认框；成功创建默认停用的 `AUDIT_LOG` 规则（`已停用`）、编辑描述、弹窗确认删除后恢复空态。
3. **会话清单 036 T013（`/admin/sessions`）**：活跃会话展示 `已完成 1/2`（`ProbeAlpha` / `ProbeBeta`）；切至已清空会话显示空态且无残留；已归档会话可读回 `ArchiveDone`（`1/1`）；切回活跃会话发送 `PLANCONTINUE` 后实时刷新至 `已完成 2/2`。

## 5. 仍缺外部资源未完成

以下事项**未计入本轮完成**，须具备相应外部凭据、渠道或独立人员后再行验收：

- **016 T005**：三个业务 Agent 连续两个自然日向真实目标渠道送达对账，以及独立使用者 30 分钟内完成部署。
- **真实模型与外部服务**：DeepSeek / Kimi 等已授权真实模型联调、可选 Mem0 外部服务联调。
- **真实模型行为验收**：`evals/suite-001`（`suite-001@2`）真实模型基线、036 T015（跨文件 / 替代搜索 / 简单查询）与 037 T016 在真实大模型下的自然决策表现。
- **依赖治理后续**：Spring Boot 4 迁移与 `config/dependency-check-suppressions.xml` 四条抑制清理（见 [boot4-migration-checklist.md](./boot4-migration-checklist.md)）；管理台 `vue-tsc >= 3.4.3` 升级。
