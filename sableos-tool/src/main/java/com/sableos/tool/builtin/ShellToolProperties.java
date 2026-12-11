package com.sableos.tool.builtin;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * 命令执行结果与超时的配置（{@code sableos.tools.shell.*}，039 的 FR-012）。
 *
 * <p>四个键互相独立：
 *
 * <ul>
 *   <li>{@code timeout} —— <b>整次调用唯一的截止时间</b>：等待进程结束、收集两路输出与超时清理共用这一份预算；
 *   <li>{@code stdout-max-bytes} / {@code stderr-max-bytes} —— 每路<b>保留</b>的字节上限（头部 + 尾部两段合计）。
 *       超限后仍持续排空管道（否则子进程写阻塞、会被误判超时），只截断模型可见的内容；
 *   <li>{@code publish-max-bytes} —— 每路<b>发布</b>的字节上限（045）。决定运行事件流里推出去多少增量，
 *       与保留上限是两个独立的界：保留上限管「模型最终看到的结果」，发布上限管「过程中推给 SSE 的量」。
 * </ul>
 *
 * <p>默认值与 039 之前的可见行为兼容：超时仍是 30 秒、输出按 64 KiB 每路保留（此前是无上限）。显式配置成 非正数在<b>启动期快速失败</b>，不静默回落——一个写错的 0
 * 会让结果永远为空，比启动失败更难查。
 *
 * <p>三个上限用包装类型 {@code Integer}：record 的原始 {@code int} 在零配置部署下会被绑成 {@code 0}（027 踩过， 见 AGENTS
 * §10-C），包装类型才能把「没配」与「配成 0」区分开。
 *
 * @param timeout 整次调用的截止时间
 * @param stdoutMaxBytes stdout 保留上限（字节）
 * @param stderrMaxBytes stderr 保留上限（字节）
 * @param publishMaxBytes 每路增量发布上限（字节）
 */
@ConfigurationProperties(prefix = "sableos.tools.shell")
public record ShellToolProperties(
    Duration timeout, Integer stdoutMaxBytes, Integer stderrMaxBytes, Integer publishMaxBytes) {

  /** 默认超时：30 秒（与 039 之前的既有行为一致）。 */
  public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

  /** 每路默认保留 64 KiB（头部 32 KiB + 尾部 32 KiB）。 */
  public static final int DEFAULT_MAX_BYTES = 64 * 1024;

  /** 每路默认发布 32 KiB（045）：足够看清进度，又不会把 SSE / 浏览器 DOM 推爆。 */
  public static final int DEFAULT_PUBLISH_MAX_BYTES = 32 * 1024;

  /** 上限下限：至少要能放下「头部 1 字节 + 尾部 1 字节」。 */
  public static final int MIN_MAX_BYTES = 2;

  /** 发布上限下限：至少要能放下一条普通日志行。 */
  public static final int MIN_PUBLISH_MAX_BYTES = 16;

  /** 045 之前的可见行为：三个键和以前一样（新增的发布上限取默认值）。 */
  public ShellToolProperties(Duration timeout, Integer stdoutMaxBytes, Integer stderrMaxBytes) {
    this(timeout, stdoutMaxBytes, stderrMaxBytes, null);
  }

  /**
   * 045 增加了 {@code publishMaxBytes}，类里有 <b>两个</b> 构造器，Spring Boot 不再能自动认出规范构造器 （AGENTS §10-C
   * 的同一坑：第二构造器出现后必须显式 {@code @ConstructorBinding}，否则启动期报 {@code No default constructor found}）。
   */
  @ConstructorBinding
  public ShellToolProperties {
    timeout = (timeout == null) ? DEFAULT_TIMEOUT : timeout;
    if (timeout.isZero() || timeout.isNegative()) {
      throw new IllegalArgumentException("sableos.tools.shell.timeout 必须为正数，实际为 " + timeout);
    }
    stdoutMaxBytes =
        requireLimit("stdout-max-bytes", stdoutMaxBytes, MIN_MAX_BYTES, DEFAULT_MAX_BYTES);
    stderrMaxBytes =
        requireLimit("stderr-max-bytes", stderrMaxBytes, MIN_MAX_BYTES, DEFAULT_MAX_BYTES);
    publishMaxBytes =
        requireLimit(
            "publish-max-bytes", publishMaxBytes, MIN_PUBLISH_MAX_BYTES, DEFAULT_PUBLISH_MAX_BYTES);
  }

  private static Integer requireLimit(String key, Integer value, int minimum, int fallback) {
    if (value == null) {
      return fallback;
    }
    if (value < minimum) {
      throw new IllegalArgumentException(
          "sableos.tools.shell." + key + " 必须 ≥ " + minimum + "，实际为 " + value);
    }
    return value;
  }
}
