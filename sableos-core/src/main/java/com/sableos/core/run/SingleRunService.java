package com.sableos.core.run;

import java.util.function.Consumer;

/** 单次非交互执行编排服务（纯 core，可无 Spring / 无 Picocli 独立单测）。 */
public interface SingleRunService {

  /**
   * 执行一次非交互单次运行。
   *
   * @param request 经 stage A 初步校验的请求
   * @param externalCancellation 外层信号钩子注入的取消令牌；null 时内部自建
   * @param eventListener 非 null 时实时接收统一运行事件（含唯一 RUN_TERMINAL）
   * @return 不可变终态结果视图
   */
  SingleRunOutput execute(
      SingleRunRequest request,
      CancellationToken externalCancellation,
      Consumer<RunEvent> eventListener);

  /** 新建会话使用的渠道名。 */
  String CHANNEL = "cli-run";

  /** 运行表里的固定入口名。 */
  String ENTRY_POINT = "cli_run";
}
