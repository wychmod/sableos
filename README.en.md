<!-- markdownlint-disable MD033 MD041 -->

<p align="center">
  <img src="docs/images/logo.svg" alt="SableOS: Self-hosted Java Agent OS" width="128">
</p>

<h1 align="center">SableOS</h1>

<p align="center">
  <strong>Define each Agent in a directory. Run them all from one JAR.</strong><br>
  A Java-native, self-hosted Agent OS (Agent Harness Runtime) built for controllable, auditable single-node and private deployments.
</p>

<p align="center">
  <a href="https://github.com/wychmod/sableos/releases/tag/v0.2.0"><img src="https://img.shields.io/github/v/release/wychmod/sableos?label=Release&color=brightgreen" alt="Release"></a>
  <a href="https://github.com/wychmod/sableos/actions/workflows/ci.yml"><img src="https://github.com/wychmod/sableos/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <a href="https://wychmod.github.io/sableos/"><img src="https://img.shields.io/badge/Website-wychmod.github.io%2Fsableos-blue" alt="Website"></a>
  <img src="https://img.shields.io/badge/JDK-21%2B-orange" alt="JDK 21+">
  <img src="https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F" alt="Spring Boot 3.5">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-blue" alt="Apache License 2.0"></a>
</p>

<p align="center">
  <a href="README.md">简体中文</a> | <strong>English</strong>
</p>

<p align="center">
  <a href="https://wychmod.github.io/sableos/">Website</a> ·
  <a href="https://github.com/wychmod/sableos/releases/tag/v0.2.0">Download v0.2.0</a> ·
  <a href="#key-features">Features</a> ·
  <a href="#quick-start">Quick Start</a> ·
  <a href="#what-an-agent-looks-like">Agent Format</a> ·
  <a href="#architecture">Architecture</a> ·
  <a href="specs/060-single-node-release/acceptance-report.md">Acceptance & Roadmap</a> ·
  <a href="#documentation">Docs</a> ·
  <a href="CONTRIBUTING.md">Contributing</a>
</p>

<!-- markdownlint-enable MD033 MD041 -->

---

**Current release: v0.2.0 single-node kernel (including 062 Persona Library and 063 Local Knowledge Base)** — JDK 21, Spring Boot 3.5, Apache License 2.0. Uses SQLite and a local workspace by default, serving the CLI, REST/SSE APIs, cron scheduler, and embedded Vue 3 console from a single executable JAR.

> **Scope notice**: When you configure external LLM providers, MCP servers, or notification webhooks, relevant data is sent to those services — review data flows before deploying. Multi-tenancy, SSO, distributed scheduling, and enterprise IM inbound channels are planned; see [Roadmap](#roadmap) and [Deployment Boundaries](#deployment-boundaries).

## Why SableOS

SableOS owns the **runtime (Agent Harness OS)** layer in the AI stack:

- **LLM frameworks** (Spring AI, LangChain4j) give you libraries, leaving you to build hosting, scheduling, approvals, and audit trails yourself;
- **Cloud workflow builders** (Dify, Coze) focus on hosted visual flows and often tie state to a cloud platform;
- **SableOS** gives Java teams a **self-hosted Agent runtime**: plug into existing JVM / Spring Boot operations, define Agents as plain directories, and govern reasoning loops, tools, memory, schedules, approvals, and full audit trails in one process.

> **Core formula**: `Natural Language (AGENT.md) + Memory + Tools / MCP + Skills + Schedules + Sandbox & Audit = A Governable Agent`

## Key Features

- **Directory-as-Agent**: Each Agent lives at `.sableos/agents/<name>/AGENT.md` (YAML frontmatter for provider, tools, and schedules; Markdown body for instructions). Run multiple Agents side by side with zero backend boilerplate.
- **Built-in Persona Library (12 presets + custom)**: Covers 9 categories (engineering, data, product, research, security, ops, support, content, general) with CLI, REST, and Web Console management plus copy-in instantiation into standalone Agents.
- **Local Knowledge Base (063)**: Parses 6 document formats, splits with heading awareness, deduplicates by SHA-256, and builds a two-stage double-buffered index. Retrieval is hybrid keyword + vector RRF. After an Agent binds a knowledge base, it can search with the `retrieve_knowledge` tool; unbound knowledge bases are denied by default.
- **Custom, Controllable ReAct Loop**: Spring AI automatic tool execution is intentionally disabled. SableOS explicitly manages context budgets, iteration limits, tool dispatch, cost estimation, and checkpoint resumption (`--resume`).
- **29 Built-in Tools + MCP**: File I/O and search, shell, HTTP/web, memory, notifications, human-in-the-loop prompts, task tracking, and read-only delegation — plus external MCP Server integration.
- **Application-Layer Sandbox & Approval Recheck**: File path, shell command, and network allowlists; sensitive tool calls can pause for approval and are re-verified for target and permission drift right before execution.
- **Single-JAR Triple Surface**: One process delivers the CLI (`chat` / `run` / `eval`), REST + SSE + OpenAPI, and an embedded Vue 3 console (`/admin/`).
- **Two-Layer Memory & Full Audit Trail**: Separate session history and pluggable long-term memory (Markdown / SQLite / Mem0); every model call (`llm_calls`) and tool call (`tool_invocations`) is persisted and queryable by run, session, or `traceId`, paired with baseline regression evaluations (`eval`).

## Console Preview

The embedded Vue 3 console is served at `/admin/` in the same process as the REST API (with EN/ZH support, live sessions, tool inspection, persona management, hooks, and audit lookup):

| Sessions & Streaming Runs | Registered Tools & Schemas |
| --- | --- |
| ![Session console view](website/assets/img/console-session.png) | ![Tools console view listing 29 registered tools](website/assets/img/console-tools.png) |

![Audit console view showing model and tool calls for a session](website/assets/img/console-audit.png)

## Quick Start

### Option 1: Verified v0.2.0 Release Package (No API Key Required)

Requires JDK 21 and Python 3.9+ (Python is only used by the verification script). Download `sableos-boot-0.2.0.jar`, `verify.py`, and `SHA256SUMS` from [Release v0.2.0](https://github.com/wychmod/sableos/releases/tag/v0.2.0) into an empty directory, verify checksums as shown in the [quickstart guide](examples/quickstart/README.md), and run:

```bash
java -jar sableos-boot-0.2.0.jar --version
python3 verify.py sableos-boot-0.2.0.jar
```

> On Windows, replace `python3` with `py -3` or `python`.

The script uses the built-in mock provider in a temporary directory: it verifies a CLI tool call, starts the loopback web server, confirms unauthenticated requests return `401`, writes memory after authentication, and checks SQLite model and tool audit records. A passing run ends with `PASS`, shuts down the service, and cleans up the temporary workspace.

### Option 2: Build from Source

Requires Maven 3.9+ and JDK 21:

```bash
mvn -B clean verify
python3 examples/quickstart/verify.py sableos-boot/target/sableos-boot-0.2.0.jar
```

### Keeping a Workspace & Connecting a Real Model

See the [manual deployment and upgrade guide](examples/quickstart/README.md) to keep a persistent workspace, open the console, or connect OpenAI-compatible / DeepSeek / Ollama models:

- `init` creates the `.sableos/` directory layout;
- `profile create` scaffolds a minimal Agent by default, or copies a persona into an independent Agent with `--persona <id> --provider <name>`;
- The default provider list is empty — register a provider matching `AGENT.md` first (when `--model` is omitted, the provider's `default-model` is used), confirm the Agent loads cleanly, and start with `chat --profile <name>`;
- The older [v0.1.0](https://github.com/wychmod/sableos/releases/tag/v0.1.0) release does not include `run`, `eval`, checkpoints, or the persona library.

## What an Agent Looks Like

Each Agent is defined in `.sableos/agents/<name>/AGENT.md` — YAML frontmatter declares metadata, model provider, tool permissions, and cron schedules; the Markdown body holds task instructions (adapted from [examples/lesson31](examples/lesson31/README.md)):

```markdown
---
name: weather-daily
description: Daily Beijing weather and outfit briefing
identity:
  agent_name: Weather Assistant
provider:
  name: deepseek
  model: deepseek-v4.1-flash
  temperature: 0.0
tools: [http_get, notify]
schedules:
  - id: daily
    cron: "0 0 8 * * *"
    zone: Asia/Shanghai
    message: Run the daily weather briefing by calling http_get first.
---

When triggered, call `http_get` first to fetch current weather readings, summarize temperature, precipitation, and wind speed with a brief outfit recommendation, and send the summary via the registered `notify` channel. Report failures honestly without fabricating data.
```

Shared Skills live in `.sableos/skills/<name>/` and are attached via controlled relative symlinks under each Agent's `skills/` directory rather than frontmatter.

## What You Can Do

| Capability | Entry Points & Boundaries |
| --- | --- |
| Interactive & one-shot runs | `chat` for interactive CLI; `run -a <name> -m <message> --output json2` for structured terminal results. Supports `--skill`, `--cost` estimation, and `--resume` from eligible checkpoints. |
| Console & API integration | `serve` hosts the Vue 3 console (`http://127.0.0.1:8080/admin/`, including `/admin/hooks`, `/admin/operations`, `/admin/personas`), REST APIs, run event SSE, and Swagger UI (`http://127.0.0.1:8080/swagger-ui.html`). `gateway` currently starts the same web and scheduler runtime without enterprise IM inbound channels. |
| Persona library | 12 built-in read-only presets + custom `.sableos/personas/<id>/PERSONA.md`, managed via `persona list/show/create/delete`, `/api/v1/personas`, or `/admin/personas`. `profile create <agentName> --persona <id> --provider <name> [--model <model>]` instantiates an independent copy-in `AGENT.md`. |
| Knowledge base | Manage local knowledge bases with `sableos kb list/create/import/search/rebuild/delete`, `/api/v1/knowledge-bases`, and [/admin/knowledge](http://127.0.0.1:8080/admin/knowledge). Supports 6 document formats, heading-aware chunking, SHA-256 deduplication, two-stage double-buffered indexing, and hybrid keyword + vector RRF retrieval. After an Agent binds a knowledge base, it can search with `retrieve_knowledge`; unbound knowledge bases are denied by default. |
| Scheduled jobs | Declare cron schedules in `AGENT.md` and reference registered notification channels by name. Test-run, toggle, and inspect history in the console; see [weather, tech, and GitHub digest demos](examples/lesson31/README.md). |
| Approvals, delegation & audit | Tool calls pass through grants and allowlists, can suspend for approval with pre-dispatch recheck, and support same-Agent read-only delegation (cross-Agent and async delegation off by default). Query audits by run, session, or `traceId`. |
| Regression evaluation | Run `eval --suite evals/suite-001/questions.yaml --agent <name>` against baselines; see the [eval suite guide](evals/suite-001/README.md). |

## Architecture

CLI, HTTP, and scheduling share a single JVM process. The loader parses `.sableos/agents/<name>/AGENT.md` into a `Profile`; the runtime builds context, memory, and Agent-bound knowledge retrieval results, runs its own ReAct loop against the configured provider, and dispatches tools via `ToolExecutor` (with Spring AI auto tool execution disabled). Model calls are recorded in `llm_calls`, tool calls in `tool_invocations`, and session history, long-term memory, and index generations are managed separately.

![SableOS single-node architecture](docs/images/architecture.svg)

### Delivered Modules (11 Maven Modules)

The parent POM currently includes 11 modules. The persona library stores files in the workspace. The knowledge base adds five V23 tables plus SQLite FTS5 / PostgreSQL `tsvector` indexes, and dual-track Flyway migrations (SQLite / PostgreSQL) now go up to **V23**.

| Delivered Modules | Responsibilities |
| --- | --- |
| `sableos-cli`, `sableos-channel-cli`, `sableos-web` | Picocli CLI, terminal interaction, REST/SSE APIs, and embedded Vue 3 admin console |
| `sableos-core` | Agent & Skill loading, run orchestration, ReAct loop, context budgeting, approvals, delegation, checkpoints, and scheduling |
| `sableos-persona` | 12 built-in read-only persona presets, custom `PERSONA.md` CRUD, and copy-in instantiation |
| `sableos-knowledge` | Six-format parsing, heading-aware chunking, two-stage double-buffered indexing, hybrid keyword + vector RRF retrieval, and the `retrieve_knowledge` tool |
| `sableos-provider`, `sableos-tool`, `sableos-memory` | Explicit model mapping, 29 built-in tools + MCP client, application-layer sandbox, and pluggable long-term memory (Markdown / SQLite / Mem0) |
| `sableos-storage`, `sableos-boot` | JPA + dual-track Flyway migrations (up to V23), auto-configuration, and fat JAR assembly |

### Persona Library & Agent vs. Skill

Built-in read-only presets: `code-reviewer`, `data-analyst`, `general-assistant`, `product-analyst`, `qa-engineer`, `research-assistant`, `security-auditor`, `software-engineer`, `sre-troubleshooter`, `support-specialist`, `system-architect`, and `technical-writer` across 9 categories.

- **Agent vs. Skill**: An Agent owns responsibilities, schedules, and permissions; a Skill supplies reusable steps and reference material via controlled relative symlinks under `skills/`.
- **Copy-in Personas**: Instantiating a persona writes an independent `.sableos/agents/<agentName>/AGENT.md`; editing or deleting the source persona later never mutates existing Agents. Built-in presets are immutable, and path traversal, symlink escapes, and plaintext secret keys are rejected. The console previews generated output before creation and invalidates stale previews on any form edit.

```bash
sableos persona list --source builtin --category engineering
sableos persona list --source custom --keyword review
sableos persona show code-reviewer
sableos persona create team-reviewer --file ./PERSONA.md
sableos profile create review-bot --persona team-reviewer --provider <name>
sableos persona delete team-reviewer --yes
```

REST endpoints include `GET /api/v1/personas` (filterable by `source`, `category`, `keyword`), `GET /api/v1/personas/{id}`, `POST /api/v1/personas`, `PUT /api/v1/personas/{id}`, `DELETE /api/v1/personas/{id}`, and `POST /api/v1/personas/{id}/instantiate` (pass `previewOnly: true` to return generated `AGENT.md` without writing to disk).

### Local Knowledge Base

The knowledge base keeps documents and index generations separate: parsing, chunking, and embedding happen in a `STAGING` generation, and the runtime atomically switches to `ACTIVE` only after every step succeeds. A failed build leaves the previous index intact. By default `sableos.embedding.enabled=false`, so the out-of-the-box path runs in keyword-retrieval fallback mode; semantic / hybrid retrieval activates after an embedding provider (`openai`, `dashscope`, or offline `mock`) is enabled in config. Each Agent's `knowledge_bases` binding is the retrieval boundary. `retrieve_knowledge` returns stable citations `[kbId:docPath#chunkIndex]` and distinguishes empty hits, unbound knowledge bases, and degraded results.

```bash
sableos kb list
sableos kb create --name team-docs
sableos kb import kb_xxx .sableos/knowledge/imports/guide.md
sableos kb search kb_xxx "deployment steps"
sableos kb rebuild kb_xxx
sableos kb delete kb_xxx --yes
```

Import paths must stay inside the default import root `<workspace>/knowledge/imports/` (the default workspace is `.sableos/`); paths outside that root are rejected for path-traversal protection. Pass `--embedding-provider mock` only when the `mock` provider is enabled in config.

REST covers knowledge-base CRUD, document upload and deletion, `rebuild`, `generations`, and debug search. Deleting a knowledge base that an Agent still references returns `409 KNOWLEDGE_BASE_IN_USE` with `boundAgents`. The `/admin/knowledge` console supports EN/ZH, capacity and generation status, upload, rebuild, debug search, and in-use deletion warnings, and does not use `v-html`.

![Relationship between Agents and Skills](docs/images/docs-agent-vs-skill.svg)

> **Admin console build note**: Frontend sources live in `sableos-web/src/main/frontend/`. Built assets are committed and packaged directly by Maven; after changing frontend code, run `npm ci && npm run build` inside `sableos-web/src/main/frontend/` and commit the updated static files.

## Deployment Boundaries

- **Network & auth**: Binds to `127.0.0.1` by default (set `SERVER_ADDRESS` explicitly to listen externally). Security mode defaults to `enforced` with an empty token list — protected session and run endpoints require credentials, and the console stores access tokens in browser local storage. Fixed console sessions are shared among authenticated principals while runs stay isolated per initiator.
- **Admin routes & sandbox scope**: Agent file management and allowlist management routes rely on deployment-layer access controls. Allowlist administration is enabled by default and can be disabled with `SABLEOS_SANDBOX_ADMIN_ENABLED=false`. Put the entire service behind authentication, TLS, and network controls before exposing it off-host. Application-layer path, command, and network rules do not provide OS-level isolation.
- **Upgrades & databases**: Stop the process and back up the workspace and database before upgrading. PostgreSQL migrations are provided alongside SQLite, while current offline release verification runs on SQLite. Documented dependency-check exceptions are listed in [config/dependency-check-suppressions.xml](config/dependency-check-suppressions.xml).

## Roadmap

Release gates, pending field verification items, and future extensions are tracked in the [acceptance and priority report](specs/060-single-node-release/acceptance-report.md):

| Stage | Status | Scope |
| --- | --- | --- |
| **v0.2.0 + 062 Single-Node Kernel** | Delivered | CLI, Vue 3 console, REST/SSE, cron scheduling, two-layer memory, 29 built-in tools + MCP, approval recheck, auditing, checkpoints, cost estimates, evals, and 10 modules including Persona Library (Flyway V22) |
| **063 Local Knowledge Base** | Delivered | 11th Maven module `sableos-knowledge` (Flyway V23), CLI / REST / console knowledge-base management, two-stage double-buffered indexing, and Agent-bound `retrieve_knowledge` retrieval |
| **P1 · Field Verification** | In Progress | Live LLM tasks, two-day real notification delivery, sustained load testing, PostgreSQL deployment evidence, and dependency upgrades |
| **P2 · Extensions & Multi-Node** | Planned | Feishu / WeCom / DingTalk inbound channels, multi-tenancy & SSO, distributed scheduling, and cross-node collaboration (A2A) |

## Documentation

> Note: Detailed design and research documents under `docs/` are primarily written in Chinese.

| Document | Description |
| --- | --- |
| [Quickstart & Upgrade Guide](examples/quickstart/README.md) | Release checksum verification, persistent workspace setup, console login, real model config, and v0.1.0 upgrades |
| [Example Agents](examples/lesson31/README.md) | Ready-to-run weather, tech digest, and GitHub daily Agents |
| [Evaluation Suite](evals/suite-001/README.md) | Regression testing and baseline comparison via `sableos eval` |
| [Acceptance & Priority Report](specs/060-single-node-release/acceptance-report.md) | P0 release gates, P1 verification queue, and P2 roadmap |
| [Technical Solution](docs/TechnicalSolution.md) | Architecture, module boundaries, and API contracts |
| [Demand Analysis](docs/DemandAnalysis.md) | Requirements, data model, and milestones |
| [Industry Research](docs/IndustryResearch.md) | Agent OS landscape and SableOS positioning in the Java ecosystem |
| [Project Overview](docs/sableos.md) | Public positioning and background |
| [AI Programming Guide](docs/AiProgrammingGuide.md) | Spec-Kit development and acceptance workflow |
| [Community](docs/sable-labs.md) | Background on the sable-labs community |
| [AGENTS.md](AGENTS.md) | Repository-wide engineering rules and AI coding agent guide |

## Contributing

Issues and Pull Requests are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md) for guidelines. AI coding agents working in this repository should read [AGENTS.md](AGENTS.md) first.

## License

Licensed under the [Apache License 2.0](LICENSE).
