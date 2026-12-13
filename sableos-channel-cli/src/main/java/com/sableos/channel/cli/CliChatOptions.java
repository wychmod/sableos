package com.sableos.channel.cli;

import com.sableos.core.terminal.TerminalRenderMode;
import java.util.List;

/**
 * {@code sableos chat} 的可选参数（026 / 051）。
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
 * @param skills 051：启动后第一轮点名的已绑定 Skill（绑定目录名）；空表 = 不点名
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
    int pageSize,
    List<String> skills) {

  public static final int DEFAULT_PAGE_SIZE = 20;
  public static final int MAX_PAGE_SIZE = 100;

  public CliChatOptions {
    profileName = (profileName == null || profileName.isBlank()) ? "default" : profileName.trim();
    userId = (userId == null || userId.isBlank()) ? "unknown" : userId.trim();
    renderMode = renderMode == null ? TerminalRenderMode.detect() : renderMode;
    skills = (skills == null) ? List.of() : List.copyOf(skills);
    if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
      throw new IllegalArgumentException("分页大小必须在 1 到 100 之间");
    }
    boolean conflictingTarget = startNew || sessionId != null;
    if (select && conflictingTarget) {
      throw new IllegalArgumentException("--select 不能与 --new 或 --session 同时使用");
    }
    // 051：--select 的 Agent 要到交互选择之后才知道，而点名要求「进入对话循环前完成绑定校验」。
    // 为守住「校验先于任何会话创建」，两者不允许组合（不给「先选再校验」留半成品的窗）。
    if (select && !skills.isEmpty()) {
      throw new IllegalArgumentException("--skill 不能与 --select 同时使用（请直接指定 --profile 或 --session）");
    }
  }

  /** 026 的 10 参兼容构造：不点名 Skill。 */
  public CliChatOptions(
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
    this(
        profileName,
        userId,
        startNew,
        sessionId,
        select,
        filterAgent,
        filterStatus,
        filterKeyword,
        renderMode,
        pageSize,
        List.of());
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
