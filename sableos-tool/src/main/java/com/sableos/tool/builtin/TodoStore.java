package com.sableos.tool.builtin;

import java.util.List;

/**
 * 任务清单存储。按 {@code sessionId} 分桶，一次写入即整表覆盖。
 *
 * <p>本期只有内存实现。重启丢失是明确边界；以后要持久化，换实现即可，工具签名不变。
 */
public interface TodoStore {

  /**
   * 用这份列表整体覆盖该会话的清单。空列表表示清空。
   *
   * @param sessionId 会话标识，不能为空
   * @param todos 完整清单（调用方已校验），不能为 null
   */
  void replace(String sessionId, List<TodoItem> todos);

  /**
   * 读取该会话的清单。从未写过时返回空列表，不新建桶。
   *
   * @param sessionId 会话标识，不能为空
   * @return 不可变快照
   */
  List<TodoItem> get(String sessionId);
}
