# 061 任务

- [x] T001 [US1] [FR-001] SQLite 受控竞争与重试边界测试，核对显式新会话的单次插入和属主（见 [acceptance-report.md](./acceptance-report.md#1-本地实测通过)）。
- [x] T002 [US1] [FR-002] [SC-001] PostgreSQL 16 实例迁至 V22 与保留/中断对账实测、CI service、4 小时长稳与性能对照（见 [acceptance-report.md](./acceptance-report.md#2-4-小时单机稳定性与性能实测对照)）。
- [x] T003 [US2] [FR-003] [SC-002] 固定评测扩至 `suite-001@2`（6 题离线通过），036 T013/T014 与 037 T016 离线机制复核通过；真实模型与 016 T005 单列未完成（见 [acceptance-report.md](./acceptance-report.md#5-仍缺外部资源未完成)）。
- [x] T004 [US2] [FR-004] [SC-002] 运维管理台（`/admin/operations`、`/admin/hooks`）构建与浏览器实测、回环默认与鉴权、npm 严重漏洞修复及 [Boot 4 迁移清单](./boot4-migration-checklist.md)。
- [x] T005 [US2] [SC-002] 修复 `SuspendedRunState.snapshot(null)` 交互恢复缺陷并补回归测试，全量 `mvn -B clean verify`（2,335 Surefire + 8 Failsafe 全绿）并记录尚缺证据。
