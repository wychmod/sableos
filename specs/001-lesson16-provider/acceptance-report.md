# Provider 验收报告

2026-12-02 跑通指定的 OpenAI 兼容服务与 `deepseek-v4.1-flash`。`ProviderSmokeIT` 检验非空答复与一条成功模型审计，包含 Provider、模型、用量及耗时。默认 Maven 门禁中 Provider 模块 30 项通过，涵盖路由、模型配置与工具协议适配。

真实工具调用经第 27、28 节集成测试验证。默认 `DEEPSEEK_API_KEY` 接入仍可用，验收可通过 `SABLEOS_IT_PROVIDER_BASE_URL` 和 `SABLEOS_IT_PROVIDER_MODEL` 选择兼容服务。运行时模型密钥来自环境变量。

参见 [第 31 节实测记录](../016-lesson31-demos/acceptance-report.md)。
