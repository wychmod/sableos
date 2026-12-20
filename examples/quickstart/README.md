# v0.2.0 单机验证与部署

## 1. 核对文件

从 [v0.2.0 Release](https://github.com/wychmod/sableos/releases/tag/v0.2.0) 下载 JAR、`verify.py` 和 `SHA256SUMS`，在该目录执行。Linux 用 `sha256sum -c SHA256SUMS`，macOS 用 `shasum -a 256 -c SHA256SUMS`。Windows PowerShell 可用下列命令。

```powershell
foreach ($name in 'sableos-boot-0.2.0.jar', 'verify.py') {
    $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $name).Hash
    if ((Get-Content SHA256SUMS) -notcontains "$hash  $name") { throw "校验失败 $name" }
}
py -3 verify.py sableos-boot-0.2.0.jar
```

运行时使用 JDK 21。`verify.py` 需要 Python 3.9+，仅用标准库。它不改已有工作区。看到 `PASS` 后可退出，或继续创建便于试用的工作区。

## 2. 留下自己的工作区

在一个仅含 JAR 的新目录里执行 `java -jar sableos-boot-0.2.0.jar init`。将下列两个文件按 UTF-8 保存，创建 `mock-agent` 子目录。模型使用本地 mock，真实的工具仍会写入记忆。

`application.yaml` 放在 JAR 旁边。

```yaml
server:
  address: 127.0.0.1
  port: 8080
sableos:
  providers:
    - name: mock
      type: mock
  sandbox:
    admin:
      enabled: false
```

`.sableos/agents/mock-agent/AGENT.md` 包含首尾两个 `---` 分隔符。

```markdown
---
name: mock-agent
provider:
  name: mock
  model: mock-model
tools: [save_memory]
---
只用于本地验证。
```

在 JAR 所在目录执行。第一条应返回 `COMPLETED` 和 `toolExecutedCount: 1`。第二条启动交互，输入 `/quit` 退出。

```bash
java -jar sableos-boot-0.2.0.jar run -a mock-agent -m "记住：本地测试" --output json2
java -jar sableos-boot-0.2.0.jar chat --profile mock-agent
```

## 3. 打开管理台

设置临时令牌。只在本机查看，保留原值用于管理台。共享终端请使用密钥管理工具，避免投屏或日志泄露。

```bash
export SABLEOS_SECURITY_TOKENS_0_ID=local
export SABLEOS_SECURITY_TOKENS_0_TOKEN="$(python3 -c 'import secrets; print(secrets.token_hex(24))')"
printf '%s\n' "$SABLEOS_SECURITY_TOKENS_0_TOKEN"
java -jar sableos-boot-0.2.0.jar serve
```

Windows PowerShell 等价写法如下。

```powershell
$env:SABLEOS_SECURITY_TOKENS_0_ID = 'local'
$env:SABLEOS_SECURITY_TOKENS_0_TOKEN = py -3 -c "import secrets; print(secrets.token_hex(24))"
$env:SABLEOS_SECURITY_TOKENS_0_TOKEN
java -jar sableos-boot-0.2.0.jar serve
```

1. 打开[健康检查](http://127.0.0.1:8080/api/v1/health)和[管理台](http://127.0.0.1:8080/admin/)。在「访问令牌」填入原值，省略 `Bearer` 前缀，移开焦点保存。用完清空，令牌保存在浏览器本地存储。
2. 在「会话」选择 `mock-agent`，发送“记住：我喜欢美式咖啡”。检查记忆和审计中的记录。模型按固定脚本回答。
3. 应用集成见 [OpenAPI](http://127.0.0.1:8080/v3/api-docs)。带 `Authorization: Bearer <token>` 请求 `POST /api/v1/sessions`，JSON 为 `{"profile":"mock-agent"}`。取响应 `data.id`，再向 `POST /api/v1/sessions/{id}/messages` 提交 `{"content":"记住：本地测试"}`。完整调用见 [verify.py](verify.py)。
4. 用 Ctrl-C 停服。重启后可继续查看工作区数据。端口被占用时改 `server.port`，并同步修改访问地址。

## 4. 接真实模型前

把 `application.yaml` 的 `providers` 项换成已获授权的服务，例如下列 OpenAI 兼容配置。将 `AGENT.md` 中 `provider.name` 改为 `team-model`，`provider.model` 改为实际模型标识。通过环境变量设置服务基址与密钥，重启后确认加载成功。调用可能产生费用。

```yaml
sableos:
  providers:
    - name: team-model
      type: openai
      base-url: ${MODEL_BASE_URL}
      api-key: ${MODEL_API_KEY}
```

会话或运行返回 401 时先检查环境变量及访问令牌。提示 Agent 未注册时，核对启动目录、文件名、frontmatter、Provider 名和启动日志。应用层白名单管理默认开放，示例显式关闭。服务默认仅绑定 `127.0.0.1`（需要跨机访问时才显式设置 `SERVER_ADDRESS`）；跨机部署需由受控网络或认证代理保护整站，避免直接暴露管理端口。

## 5. 从 v0.1.0 升级

1. 停服并备份旧 JAR、配置、完整 `.sableos/`（含链接、数据库和可能的 WAL 文件）以及外置数据目录。外置数据库另做一致性备份。
2. 在隔离副本上检查配置和迁移，禁用外部投递，避免重复执行定时任务。SQLite 和 PostgreSQL 迁移脚本均到 V22。默认 SQLite 离线验证不覆盖 PostgreSQL 实例。
3. 在原工作目录启用新包，检查版本、健康、登录、既有会话、记忆与审计，再恢复计划任务。新建临时工作区的自检无法代替存量数据核对。
4. 回滚时停服，成套恢复旧 JAR、配置、工作区与数据库，避免旧版本直接访问升级后的表结构。
