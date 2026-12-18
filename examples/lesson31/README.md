# 第 31 节业务 Agent 快速开始

| Agent | 北京时间 | 数据与工具 |
| --- | --- | --- |
| `weather-daily` | 08:00 | Open-Meteo。经 API 创建并使用单文件定义。 |
| `daily-tech-digest` | 09:00 | Hacker News 公开 JSON 与按需加载的公共 Skill。 |
| `github-daily` | 09:30 | GitHub Search API、内置在 Agent 目录的 Python 脚本和固定 `github_daily` MCP 工具。 |

## 1. 启动

在项目根目录使用 JDK 21、Maven 和 Python 3.9 或更新版本。Windows 上创建 Skill 软链接需要开发者模式或对应的符号链接权限。

```powershell
mvn -B clean verify
$jar = (Resolve-Path 'sableos-boot/target/sableos-boot-0.2.0.jar').Path
$demos = (Resolve-Path 'examples/lesson31').Path
$workspace = Join-Path $env:TEMP 'sableos-lesson31-demo'
python "$demos/prepare.py" $workspace
```

使用尚不存在的工作区路径。配置当前进程的 `DEEPSEEK_API_KEY` 与 `SABLEOS_DEMO_BASE_URL`，后者是 OpenAI 兼容服务基址。样例模型为 `deepseek-v4.1-flash`。更换模型时同步替换三份 `AGENT.md` 以及工作区 `application.yaml` 中的 `sableos.author.model`。从新工作区当前目录启动，MCP 用相对路径找到脚本。

```powershell
Set-Location $workspace
$env:SABLEOS_SECURITY_TOKENS_0_ID = "demo"
$env:SABLEOS_SECURITY_TOKENS_0_TOKEN = python -c "import secrets; print(secrets.token_hex(24))"
java -jar $jar serve
```

启动前将本次生成的令牌保存在本地，在管理台「访问令牌」填入原值。请勿将令牌提交到仓库或发给他人。服务绑定在回环地址，默认端口为 8080。MCP 只注册固定的无参数 `github_daily`。Python 使用已有解释器和标准库，只访问 `api.github.com`。工作区模板无需允许通用 Shell。GitHub Search 以创建时间和星标近似统计新项目。匿名请求受 GitHub 限流，可通过运行环境的 `SABLEOS_GITHUB_TOKEN` 提供 API 凭证。

## 2. 录入天气与通知渠道

在另一终端向实际服务发送请求。示例假定已从上一终端取得 `$demos` 和 `$workspace` 的值。为确保 PowerShell 把中文以 UTF-8 发送，构造 JSON 后显式编码。

```powershell
$api = 'http://127.0.0.1:8080/api/v1'
function Send-DemoJson($method, $path, $payload) {
    $json = $payload | ConvertTo-Json -Depth 8 -Compress
    Invoke-RestMethod -Method $method -Uri "$api$path" -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($json))
}
Send-DemoJson Post '/agents' @{name='weather-daily'; description='Beijing weather summary'}
$definition = Get-Content "$demos/agents/weather-daily/AGENT.md" -Encoding UTF8 -Raw
Send-DemoJson Put '/agents/weather-daily' @{content=$definition}
```

API 会生成参考资料、示例脚本和空 Skill 目录。在天气 Agent 的新目录中仅保留 `AGENT.md`。科技日报和 GitHub 日报由 `prepare.py` 初始化，启动时自动登记。

为 `lesson31-weather`、`lesson31-tech` 和 `lesson31-github` 各登记一条通知渠道。通知接收器应接受 SableOS 的 `{"content":"..."}` 格式。需要企业群原生格式时，可由接收器转换。本地回环接收器适合验收。更换域名后，通过白名单管理 API 向数据库添加新域名。应用配置中的白名单用于第一次初始化数据库。

```powershell
Send-DemoJson Post '/notify-channels' @{name='lesson31-weather'; type='webhook'; url=$env:SABLEOS_WEATHER_WEBHOOK}
Send-DemoJson Post '/notify-channels' @{name='lesson31-tech'; type='webhook'; url=$env:SABLEOS_TECH_WEBHOOK}
Send-DemoJson Post '/notify-channels' @{name='lesson31-github'; type='webhook'; url=$env:SABLEOS_GITHUB_WEBHOOK}
```

## 3. 对账

1. 在管理台分别向科技日报和 GitHub 日报的固定会话输入偏好，例如“以后请记住，我优先关注 AI 和芯片”和“以后请记住，我优先关注 Agent 框架和推理引擎”。
2. 用管理台试跑或查看 `GET /api/v2/schedules` 并立即执行。确认三条推送到达，各自带真实来源。天气应有查询和通知，科技日报还应有读取 Skill，GitHub 日报应有 `github_daily` 和三段内容。
3. 用临时 cron 验证自动触发后恢复正式时段。通过 `GET /api/v2/schedules/{id}/executions`、会话详情、SQLite 的 `llm_calls` 和 `tool_invocations` 按会话和 `traceId` 对账。发布验收需要记录真实目标渠道在三个正式时段连续两天的收件情况。
