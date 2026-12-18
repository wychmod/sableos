# 参与贡献

SableOS 用 Issue 和 Pull Request 协作。先读 [AGENTS.md](AGENTS.md)，改代码时以 [技术方案](docs/TechnicalSolution.md) 为准。

## 环境

- JDK 21
- Maven
- 改管理台时另需 Node.js。前端构建不在 Maven 里，改完 `sableos-web/src/main/frontend` 后要执行 `npm ci && npm run build`，再提交 `static/admin/`

## 改代码

1. 从 `main` 拉最新，按节开分支。
2. 已有规格的改动先改 `specs/<feature>/` 里的 spec 和 tasks，再改代码。
3. 不要改 `.specify/memory/constitution.md`。
4. 提交前在仓库根目录执行 `mvn spotless:apply`，再执行 `mvn -B verify`。本地默认跳过 OWASP 依赖扫描，CI 会单独跑。
5. 需要真实模型的集成测试带 `@Tag("integration")`，默认构建不跑。有 key 时再单独跑。

## 改文档

`docs/` 根目录六份正式文档遵守 `AGENTS.md` 第 9 章的格式。`docs/study/` 不入库。`docs/reports/` 默认不入库，已经跟踪的《阶段一待办与 PRD 核查》继续跟着仓库走。课件在 `docs/class/`。

目标是 14 个模块，v0.2.0 已交付 9 个。人格库、知识库、飞书、企微、钉钉还没有模块目录，文档里不要写成已经存在。

## Pull Request

PR 指向 `main`。说明改了什么、怎么验证的。发布范围和优先级见 [060 清单](specs/060-single-node-release/acceptance-report.md)。正式渠道连续两天收件仍在第 31 节单列验收。
