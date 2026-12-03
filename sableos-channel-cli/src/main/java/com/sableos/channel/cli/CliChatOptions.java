package com.sableos.channel.cli;

import com.sableos.core.terminal.TerminalRenderMode;

/**
 * {@code sableos chat} 的可选参数（026）。
 *
 * @param profileName Agent 名
 * @param userId 用户标识
 * @param startNew 显式新开
 * @param sessionId 指定继续的会话
 * @param select 启动时进入交互式会话选择
 * @param filterAgent 选择器的初始 Agent 筛选
 * @param filterStatus 选择器的初始状态筛选
 * @param filterKeyword 选择器的初始关键词筛选
 * @param renderMode 终端渲染模式
 * @param pageSize 选择器单页条数
 */
public record CliChatOptions(
    String profileName,
    String userId,
    boolean startNew,
    String sessionId,
    boolean select,
    String filterAgent,
    String filterStatus,
    String filterKeyword,
    TerminalRenderMode renderMode,
    int pageSize) {

  public static final int DEFAULT_PAGE_SIZE = 20;
  public static final int MAX_PAGE_SIZE = 100;

  public CliChatOptions {
    profileName = (profileName == null || profileName.isBlank()) ? "default" : profileName.trim();
    userId = (userId == null || userId.isBlank()) ? "unknown" : userId.trim();
    renderMode = renderMode == null ? TerminalRenderMode.detect() : renderMode;
    if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
      throw new IllegalArgumentException("分页大小必须在 1 到 100 之间");
    }
    boolean conflictingTarget = startNew || sessionId != null;
    if (select && conflictingTarget) {
      throw new IllegalArgumentException("--select 不能与 --new 或 --session 同时使用");
    }
  }

  /** 传统三参数入口的默认选项。 */
  public static CliChatOptions of(
      String profileName, String userId, boolean startNew, String sessionId) {
    return new CliChatOptions(
        profileName,
        userId,
        startNew,
        sessionId,
        false,
        null,
        null,
        null,
        TerminalRenderMode.detect(),
        DEFAULT_PAGE_SIZE);
  }
}
