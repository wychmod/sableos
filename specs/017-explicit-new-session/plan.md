# 显式新建会话 Plan

## 架构概览

会话标识仍只在 `SessionManager.sessionId` 一处拼出。打开会话时，调用方只提交渠道、人、Agent，以及三种意图之一：

- `STICKY`：永远回到三段式标识那一条，归档也只是标记。定时任务和管理台固定会话只用这个意图。
- `USAGE`：使用面的默认打开。粘性会话仍活动，或还不存在时，行为与现在的 `getOrCreate` 相同。粘性会话已归档时，不改那一行，另开一条空历史。
- `NEW`：无论粘性会话是否活动，都另开一条空历史，不归档、不改写已有行。

已有三段式标识继续用 `get(id)` 读取，并用现有的按标识发消息写入。创建新会话的路径不调用模型。

## 核心数据结构

### OpenIntent

嵌在 `SessionManager` 里的枚举：`STICKY`、`USAGE`、`NEW`。

### sessionId

```text
sessionId(channel, userId, profileName) = channel + ":" + userId + ":" + profileName
sessionId(channel, userId, profileName, instance) = 上式；instance 非空时再追加 ":" + instance
```

三参方法只调用四参方法。`instance` 使用不含冒号的 UUID 文本。新标识因此不等于任何三段式标识。

### open

```text
Session open(String channel, String userId, String profileName, OpenIntent intent)
```

`getOrCreate(channel, userId, profileName)` 保持原语义，等于 `open(..., STICKY)` 的实现，供定时任务、管理台固定会话和既有调用方使用。

## 模块设计

### SessionManager / JpaSessionManager

**职责：** 决定回到哪一行，或插入哪一行。

**对外接口：** `open`、原有 `getOrCreate` / `get` / `archive` / `save` / `listRecent`。

**依赖：** `SessionRepository.insertIfAbsent`。不改表结构。

`USAGE` 在粘性行不存在时走 `getOrCreate`。存在且状态不是 `archived` 时原样返回。状态是 `archived` 时走 `NEW` 的插入。`NEW` 每次生成新的 instance。并发首次 `STICKY` 仍靠 `ON CONFLICT DO NOTHING` 收成一行。并发 `NEW` 因 instance 不同而各留一行。

### 命令行

**职责：** `sableos chat` 增加 `--new` 与 `--session <id>`。两个都给时拒绝，不建行。只给 `--session` 且标识不存在时拒绝，不建行。都不给时用 `USAGE`。`--new` 用 `NEW`。

`sableos session list` 仍打印标识、Agent、状态、最后活跃时间，并限制为最近 100 条。

**依赖：** 只把意图交给 `SessionManager`，自己不拼标识。

### Web 会话接口

**职责：** `POST /api/v1/sessions` 增加可选布尔字段 `newConversation`。缺省或 false 用 `USAGE`。true 用 `NEW`。`GET` 列表仍最多 100 条，字段含标识、Agent、状态、最后活跃时间。按标识读取和发消息不变，因此归档行仍可被指定写入。

管理台 `GET/POST /api/v1/agents/{name}/session` 继续 `getOrCreate("admin", "console", name)`。

### 定时任务

**职责：** `AgentScheduler` 继续 `getOrCreate("scheduler", "scheduler", profile)`。归档后下一次执行仍写这一条。

### 记忆与审计

**职责：** 长期记忆仍按 Agent 目录写入，不按会话拆。模型调用和工具调用沿用现有审计，`session_id` 取实际跑起来的那条会话。`open(NEW)` 与 `open(USAGE)` 的插入路径不写审计。

## 模块交互

1. 命令行或 `POST /api/v1/sessions` 选择 `USAGE` 或 `NEW`，调用 `open`。
2. `open` 只通过 `sessionId` 得到标识，再读或插入 `sessions`。
3. 随后的发消息走已有处理链，审计记在返回的那条标识上。
4. 定时任务和管理台固定会话不经过 `USAGE` / `NEW`。
5. `GET /api/v1/sessions` 与 `sableos session list` 各自按最后活跃时间倒序取最多 100 行。

## 文件组织

```text
sableos-core/.../session/SessionManager.java          意图与唯一拼接
sableos-storage/.../JpaSessionManager.java            open 的三种读/插
sableos-channel-cli/.../CliChannel.java               解析 --new / --session
sableos-cli/.../ChatCommand.java                      两个选项
sableos-cli/.../SessionListCommand.java               列表上限 100
sableos-web/.../CreateSessionRequest.java             newConversation
sableos-web/.../SessionApiController.java             创建改走 open
specs/017-explicit-new-session/                       spec、plan、task、checklist
```

## 技术决策

| 决策点 | 选择 | 理由 |
| --- | --- | --- |
| 新标识 | 三段式后面加一段 UUID | 旧标识一字不改；拼接仍在 `sessionId`；不会与三段式相同 |
| 归档后的默认打开 | 仅 `USAGE` 另开新行 | 满足使用面不再写回归档粘性会话；`STICKY` 保持定时任务和管理台固定会话 |
| 按标识发消息 | 不看是否归档 | 现有「归档不阻止按标识写入」继续成立 |
| 粘性会话已归档后的再次默认打开 | 每次再开一条 | 规格写的是落点已归档就新开，不把后来那条自动变成新的默认粘性会话；要接着聊必须带标识 |
| 列表翻页 | 不做 | 规格明确保持最近 100 条 |
| 新开会话 | 不调用模型 | 只插入空历史行 |
