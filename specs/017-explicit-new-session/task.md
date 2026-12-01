# 显式新建会话 Tasks

## 文件清单

| 操作 | 文件 | 职责 |
| --- | --- | --- |
| 修改 | `sableos-core/src/main/java/com/sableos/core/session/SessionManager.java` | `OpenIntent`、四参 `sessionId`、`open` |
| 修改 | `sableos-storage/src/main/java/com/sableos/storage/JpaSessionManager.java` | 三种意图的读与插入 |
| 修改 | `sableos-channel-cli/src/main/java/com/sableos/channel/cli/CliChannel.java` | 新开、按标识继续、缺失不建行 |
| 修改 | `sableos-cli/src/main/java/com/sableos/cli/command/ChatCommand.java` | `--new`、`--session` |
| 修改 | `sableos-cli/src/main/java/com/sableos/cli/command/SessionListCommand.java` | 最近 100 条 |
| 修改 | `sableos-web/src/main/java/com/sableos/web/api/dto/CreateSessionRequest.java` | `newConversation` |
| 修改 | `sableos-web/src/main/java/com/sableos/web/api/SessionApiController.java` | 创建走 `open` |
| 修改 | 对应测试 | 覆盖 AC1–AC10 |

## T1: 唯一拼接与打开意图

**文件：** `SessionManager.java`
**依赖：** 无
**步骤：**
1. 增加 `OpenIntent`：`STICKY`、`USAGE`、`NEW`。
2. 四参 `sessionId` 承担唯一的冒号拼接；三参改为调用四参且 instance 为空。
3. 声明 `open(channel, userId, profileName, intent)`。默认实现只接受 `STICKY` 并转 `getOrCreate`，避免测试里的内存替身必须改完才能编译。

**验证：** `SessionManager.sessionId("cli","wang","default")` 仍等于 `cli:wang:default`。带 instance 的结果多一段且不相等。

## T2: 存储侧三种打开

**文件：** `JpaSessionManager.java`
**依赖：** T1
**步骤：**
1. `open(STICKY)` 调用现有 `getOrCreate`。
2. `open(USAGE)`：无行则 `getOrCreate`；未归档则返回该行；已归档则 `open(NEW)`，不改归档行。
3. `open(NEW)`：用 UUID 调四参 `sessionId`，`insertIfAbsent` 后读回空历史活动会话。

**验证：** 存储测试里同一三元组两次 `NEW` 得到两行；归档后 `USAGE` 不改旧历史；`getOrCreate` 在归档后仍返回原行。

## T3: 命令行

**文件：** `CliChannel.java`、`ChatCommand.java`、`SessionListCommand.java`
**依赖：** T2
**步骤：**
1. `chat --new` 传 `NEW`。`chat --session <id>` 只 `get`。标识不存在，或两个选项同时出现，打印失败并且不调用 `open` / `getOrCreate`。
2. 两个选项都没有时传 `USAGE`。
3. `session list` 的查询加上 `LIMIT 100`，列仍含标识、Agent、状态、最后活跃时间。

**验证：** 注入脚本只含 `/quit` 时新开会话历史为空。不存在的标识不增加行。列表在 101 行时只打印 100 行。

## T4: HTTP 与固定入口

**文件：** `CreateSessionRequest.java`、`SessionApiController.java`
**依赖：** T2
**步骤：**
1. 请求体增加 `newConversation`。true 用 `NEW`，否则用 `USAGE`。渠道仍固定 `web`。
2. 不改按标识发消息、归档、列表上限。
3. 不改 `AgentApiController` 的固定会话，也不改 `AgentScheduler` 的 `getOrCreate`。

**验证：** 不带 `newConversation` 的创建在活动粘性会话上返回原标识。带 true 的两次创建返回两个空历史标识。归档后的默认创建不追加归档行。管理台固定会话和定时执行在归档后仍写原标识。

## T5: 记忆、审计与并发

**文件：** 存储测试与 boot 测试
**依赖：** T3、T4
**步骤：**
1. 并发首次 `getOrCreate` 仍是一行。并发 `NEW` 行数等于请求数。
2. 同一 Agent 的两条会话共享 `MEMORY.md`。新会话上的模型调用和工具调用只记在该会话。
3. 只插入新会话时，该标识的 `llm_calls` 为 0。
4. 生产代码里 `channel + ":" + userId + ":" + profileName` 只出现在 `SessionManager`。

**验证：** 跑存储测试、命令行测试、Web 控制器测试和 boot 的显式新建测试。

## 执行顺序

```text
T1 → T2 → T3
         ↘
           T4 → T5
```
