# SableOS 管理台（Admin Console）

SableOS 的控制面前端：只读为主 + 会话 / 定时任务轻交互的管理台。所有业务数据都来自后端 REST 端点（核心 11 个 v1 端点 + 第 30 节的 14 个 Agent 管理端点 + 第 28 节的 v2 定时任务管理面），前端不内置 mock 数据，也不提供后端尚未实现的能力入口。

- 技术栈：Vue 3 + Vite + TypeScript（`strict`）+ vue-router
- 页面：总览、会话、Agents、定时任务、工具、记忆、通知渠道、沙箱白名单、审计查询
- 构建基址：`/admin/`
- 产物目录：`sableos-web/src/main/resources/static/admin/`

## 开发

```bash
cd sableos-web/src/main/frontend
npm ci
npm run dev
```

开发服务器默认监听 `http://localhost:5173`，`/api` 请求通过 Vite 代理转发到 `http://localhost:8080`，因此本地联调不需要处理跨域或 CORS。

接口基址由 `VITE_API_BASE` 控制，默认 `/api/v1`。需要指向其他地址时，在 `.env.local` 中覆盖：

```bash
VITE_API_BASE=/api/v1
```

## 构建

```bash
cd sableos-web/src/main/frontend
npm ci
npm run build
```

构建前会先执行 `vue-tsc --noEmit` 做类型检查，随后由 Vite 产出静态资源到 `sableos-web/src/main/resources/static/admin/`。

后端已提供 `/admin` 静态资源托管与 SPA 回落（`AdminConsoleConfiguration`）：

- `/admin` 302 到 `/admin/`，`/admin/` 返回 `index.html`；
- 所有无扩展名的 `/admin/**` 路径回落到 `index.html`，由前端 History 路由接管；
- `/admin/assets/**` 的指纹资源可长期缓存，入口页 `no-store`，发布后立即生效；
- 只接管 `/admin/**`，不影响 `/api/**` 与 Swagger UI。

本地开发仍推荐 `npm run dev` + Vite 代理，改完前端后执行 `npm run build` 重新生成 `static/admin`，再打包后端即可。

## 目录结构

```text
src/
  api/          client.ts（统一信封解析 / 超时 / ApiError / v2 base）、endpoints.ts（核心 v1 + 定时任务 v2）
  components/   布局、图标、状态徽标、骨架屏、对话框、诊断抽屉等共享组件
  composables/  Agent 清单、系统状态、全局刷新、Toast / 诊断状态
  pages/        11 个路由页面
  router/       vue-router 11 条路由
  styles/       设计 token 与全局样式（颜色、字号、间距、动效、表单、状态）
  types/        后端契约的 TypeScript 类型
  utils/        时间格式化、剪贴板
```

## 已接入端点

统一前缀 `/api/v1`，成功与失败共用响应信封 `{ code, message, data, timestamp, traceId }`。

| 方法 | 路径 | 用途 | 页面 |
| --- | --- | --- | --- |
| POST | `/sessions` | 建会话。活动的粘性会话会复用；`newConversation: true` 另开一条 | 会话 |
| POST | `/sessions/{id}/messages` | 发送消息（非流式） | 会话 |
| GET | `/sessions` | 列出会话（最近 100 条摘要，可选 `?status=`） | 会话 |
| GET | `/sessions/search` | 会话搜索与 Keyset 游标分页（`keyword` / `agent` / `status` / `cursor` / `limit`） | 会话 |
| GET | `/sessions/{id}` | 查询会话与最近历史 | 会话 |
| DELETE | `/sessions/{id}` | 软归档会话 | 会话 |
| POST | `/agents/{name}/invoke` | 无状态调用 Agent | Agents |
| GET | `/profiles` | Agent 清单（简洁视图，Agents 页已改用 `/agents`） | 会话 |
| GET | `/agents` | Agent 列表 | Agents / 记忆 |
| GET | `/agents/{name}` | Agent 详情（含文件树） | Agent 详情 |
| POST | `/agents` | 创建 Agent（name + description） | Agents |
| PUT | `/agents/{name}` | 覆写 AGENT.md | Agent 详情 |
| DELETE | `/agents/{name}` | 删除并归档 | Agents / Agent 详情 |
| POST | `/agents/{name}/generate-files` | 一句话生成文件草稿 | Agent 详情·生成 |
| POST | `/agents/{name}/files` | 保存一组文件并生效 | Agent 详情·生成 |
| GET | `/agents/{name}/memory` | 该 Agent 专属记忆 | Agent 详情·记忆 / 记忆 |
| GET | `/agents/{name}/session` | 固定管理台会话 | Agent 详情·会话 |
| POST | `/agents/{name}/session/messages` | 往固定会话发消息 | Agent 详情·会话 |
| GET | `/workspace/tree` | agents/ + archive/ 目录树 | Agent 详情·文件 |
| GET | `/workspace/file?path=` | 读文件文本（防穿越） | Agent 详情·文件 |
| POST | `/workspace/file` | 写文件文本（AGENT.md 走更新链路） | Agent 详情·文件 |
| GET | `/tools` | 工具清单 | 工具 |
| GET | `/notify-channels` | 通知渠道列表 | 通知渠道 |
| POST | `/notify-channels` | 新建渠道（重名 409） | 通知渠道 |
| PUT | `/notify-channels/{name}` | 更新渠道（不存在 404） | 通知渠道 |
| DELETE | `/notify-channels/{name}` | 删除渠道 | 通知渠道 |
| GET | `/sandbox/whitelist?type=` | 白名单列表（`FILE_PATH` / `SHELL_COMMAND` / `HTTP_DOMAIN`） | 沙箱白名单 |
| GET | `/sandbox/whitelist/{id}` | 单条白名单详情 | 沙箱白名单 |
| POST | `/sandbox/whitelist` | 新增白名单（成功 201，值非法 400，重复 409） | 沙箱白名单 |
| PUT | `/sandbox/whitelist/{id}` | 修改值与说明（`type` 不可变） | 沙箱白名单 |
| DELETE | `/sandbox/whitelist/{id}` | 删除白名单 | 沙箱白名单 |
| GET | `/agents/{name}/memory/entries` | 结构化长期记忆条目（`?includeInvalidated=`，默认 false） | 记忆·结构化条目 |
| GET | `/agents/{name}/memory/candidates` | 记忆候选列表 | 记忆·结构化条目 |
| POST | `/agents/{name}/memory/candidates/{id}/approve` | 批准候选（需显式 `scope`） | 记忆·结构化条目 |
| POST | `/agents/{name}/memory/candidates/{id}/reject` | 拒绝候选 | 记忆·结构化条目 |
| POST | `/agents/{name}/memory/candidates/{id}/reconcile` | 待对账候选收敛 | 记忆·结构化条目 |
| POST | `/agents/{name}/memory/entries` | 授权写入长期记忆条目 | 记忆·结构化条目 |
| DELETE | `/agents/{name}/memory/entries/{entryId}` | 授权作废长期记忆条目 | 记忆·结构化条目 |
| GET | `/sessions/{sessionId}/audit` | 按会话分页查模型 / 工具审计（`llmLimit` / `llmBefore` / `toolLimit` / `toolBefore`，各 1..200，缺省 50），附 Token 用量汇总 | 审计查询 |
| GET | `/audit/traces/{traceId}` | 按 traceId 分页查模型 / 工具审计，参数同上；结果按主体可见性过滤 | 审计查询 |
| GET | `/health` | 存活检查 | 全局 / 总览 |
| GET | `/info` | 系统信息与 Provider 连通状态 | 全局 / 总览 |

第 28 节的定时任务管理走 v2 前缀（`API_BASE_V2`，默认 `/api/v2`），管理台只调用 v2：

| 方法 | 路径 | 用途 | 页面 |
| --- | --- | --- | --- |
| GET | `/schedules` | 列出活动定时任务 | 定时任务 |
| GET | `/schedules/{scheduleId}/executions` | 某任务的执行历史 | 定时任务 |
| POST | `/schedules/{scheduleId}/run` | 立即执行一次 | 定时任务 |
| PUT | `/schedules/{scheduleId}` | 启用 / 停用 | 定时任务 |

通知渠道、沙箱白名单、记忆条目与审计查询均已进入管理台（见上表）。审计查询页按会话 / traceId 两种模式查询，两张表各自独立游标翻页，用量汇总区分 `null`（不可用）与 `0`。

约定与实现细节：

- 会话 id 形如 `web:alice:default`，进入路径参数前统一 `encodeURIComponent`。
- 只有 HTTP 2xx 且 `code = 0` 视为成功；其余情况解析信封后抛出包含 `httpStatus / code / message / traceId` 的错误。
- 错误文案直接展示后端 `message`，不做二次翻译；`traceId` 同时出现在区块内与可折叠的诊断面板中。
- 超时：普通查询 15 秒，`GET /info` 20 秒，发消息与 Agent 试运行 90 秒（大于后端 60 秒，保证能收到 504）。
- 会话历史最多返回最近 100 条，页面已在时间线顶部标注。
- 归档为软归档，归档后仍可查看历史，后端也不会阻止继续发消息；页面按此语义提示。

## 不包含的能力

以下能力后端当前不存在，前端不做实现，也不放置“敬请期待”的假入口：

- 长期记忆的编辑正文与按关键词检索（条目列表、授权写入、授权作废均已接入 `GET/POST /agents/{name}/memory/entries` 与候选审核链路）
- Agent 的新增、修改、删除、文件上传（Agents 页已有增删改与文件编辑，此处仅指上传）
- 通过 API 增删改定时任务的 cron 定义（定义仍写在 `AGENT.md`；页面只管理运行状态与执行）
- 登录、注册、API Key、JWT、RBAC、多租户
- Prometheus 指标、Token 统计
- Webhook 触发、工具调用历史、LLM 调用历史

## 视觉规范

- 纯黑底（`#000`）+ `#0d0d0d` / `#111` 面板 + `1px solid #222` 分层，不使用渐变、玻璃拟态与发光阴影。
- 橙色 `#f97316` 只用于激活导航、关键数值、链接与焦点环，不做大面积铺色。
- 正文 Inter / 系统中文字体，ID、JSON、工具名使用等宽字体；所有 token 集中在 `src/styles/tokens.css`。
- 状态同时以文字与颜色表达；所有交互元素有可见焦点环，动效遵循 `prefers-reduced-motion`。
- 响应式：≥ 1200px 完整侧栏，768–1199px 图标栏 + 悬浮提示，< 768px 抽屉导航，会话页改为上下布局。
