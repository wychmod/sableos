package com.sableos.core.prompt;

import com.sableos.core.artifact.PublishArtifact;

/**
 * 超阈值工具结果的外置缓存发布口（019 → 034 生产端接线）。
 *
 * <p>019 只负责「把哪条结果外置」，物理落盘、受管根核实与登记由实现类完成。未装配实现时退回内联缓存，行为与 019 Phase 1 一致。
 *
 * <p><b>为什么分两步</b>：019 的引用行写在主事务里，而产物登记是另一次写。SQLite 默认 {@code transaction_mode=IMMEDIATE}
 * 下主事务一开始就持写锁，嵌套开第二个事务只会等到 {@code busy_timeout} 后失败。因此「写文件 + 预分配
 * ID」在主事务内完成（不碰数据库），真正登记推迟到主事务提交后：提交成功则登记，回滚则删文件。
 */
public interface ToolResultCachePublisher {

  /**
   * 写受管文件并预分配产物 ID（不写数据库）。
   *
   * @param request 待发布的正文与来源
   * @return 待登记句柄；未装配、无法定位来源运行、超过单文件上限或沙箱拒绝时返回 {@code null}，由调用方退回内联缓存
   */
  Prepared prepare(PublishRequest request);

  /**
   * 登记 {@link #prepare} 写出的文件。调用点应在主事务提交后（实现自行用独立事务兜住残余的活动事务）。
   *
   * @param prepared 待登记句柄
   * @return 登记结果；只有 {@link RegistrationOutcome#FAILED} 才可 {@link #discard(Prepared)} 删文件
   */
  RegistrationOutcome register(Prepared prepared);

  /** 丢弃未登记成功的文件（尽力而为，不抛异常）。 */
  void discard(Prepared prepared);

  /** 未装配时的空实现：一律退回内联缓存。 */
  ToolResultCachePublisher NONE =
      new ToolResultCachePublisher() {
        @Override
        public Prepared prepare(PublishRequest request) {
          return null;
        }

        @Override
        public RegistrationOutcome register(Prepared prepared) {
          return RegistrationOutcome.FAILED;
        }

        @Override
        public void discard(Prepared prepared) {}
      };

  /** 登记结果。 */
  enum RegistrationOutcome {
    /** 本次登记成立。 */
    REGISTERED,
    /** 存储键 / 产物 ID 已被占用：文件归属既有登记，<b>不得删除</b>。 */
    ALREADY_EXISTS,
    /** 确定未登记：文件可安全删除。 */
    FAILED
  }

  /**
   * 待登记的受管文件。
   *
   * @param artifactId 预分配的产物 ID（引用行已按它写入）
   * @param draft 登记请求
   * @param sizeBytes 写入字节数
   * @param sha256 写入内容的 SHA-256（丢弃时用于身份核实，不匹配则不动文件）
   */
  record Prepared(String artifactId, PublishArtifact draft, long sizeBytes, String sha256) {}

  /**
   * 发布请求。
   *
   * @param refId 019 引用标识（同时用作存储键的可读片段）
   * @param sessionId 会话标识
   * @param runId 来源运行（为 null 时不外置：产物必须可追溯到来源运行）
   * @param content 原始工具返回正文
   */
  record PublishRequest(String refId, String sessionId, String runId, String content) {}
}
