# 第 31 节实施计划

- 在 `examples/lesson31` 交付 Agent、公共 Skill、配置模板与 Python 标准库脚本。使用前序模块提供的 HTTP、Tool、Scheduler、Memory、REST；模型凭证由运行时注入。
- 天气通过已有 Agent API 创建并覆写定义。科技日报通过相对软链绑定公共 Skill。GitHub 脚本经 stdio MCP 暴露单一无参数工具，固定请求 GitHub 公开接口。
- 用临时工作区、真实模型、真实数据源和本地 HTTP 接收端验训练链路。通过短期 cron 检查自动触发，保留正式两天推送为独立发布判据。
- 复跑默认 Maven 门禁与已有 `integration` 组测试。现有集成测试继续默认支持原 Provider，通过测试环境变量切换 OpenAI 兼容地址与模型。
