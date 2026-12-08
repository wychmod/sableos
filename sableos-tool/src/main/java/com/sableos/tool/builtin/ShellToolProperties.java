package com.sableos.tool.builtin;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 命令执行结果与超时的配置（{@code sableos.tools.shell.*}，039 的 FR-012）。
 *
 * <p>三个键互相独立：
 *
 * <ul>
 *   <li>{@code timeout} —— <b>整次调用唯一的截止时间</b>：等待进程结束、收集两路输出与超时清理共用这一份预算；
 *   <li>{@code stdout-max-bytes} / {@code stderr-max-bytes} —— 每路保留的字节上限（头部 + 尾部两段合计）。
 *       超限后仍持续排空管道（否则子进程写阻塞、会被误判超时），只截断模型可见的内容。
 * </ul>
 *
 * <p>默认值与 039 之前的可见行为兼容：超时仍是 30 秒、输出按 64 KiB 每路保留（此前是无上限）。显式配置成 非正数在<b>启动期快速失败</b>，不静默回落——一个写错的 0
 * 会让结果永远为空，比启动失败更难查。
 *
 * <p>两个上限用包装类型 {@code Integer}：record 的原始 {@code int} 在零配置部署下会被绑成 {@code 0}（027 踩过， 见 AGENTS
 * §10-C），包装类型才能把「没配」与「配成 0」区分开。
 *
 * @param timeout 整次调用的截止时间
 * @param stdoutMaxBytes stdout 保留上限（字节）
 * @param stderrMaxBytes stderr 保留上限（字节）
 */
@ConfigurationProperties(prefix = "sableos.tools.shell")
public record ShellToolProperties(
    Duration timeout, Integer stdoutMaxBytes, Integer stderrMaxBytes) {

  /** 默认超时：30 秒（与 039 之前的既有行为一致）。 */
  public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

  /** 每路默认保留 64 KiB（头部 32 KiB + 尾部 32 KiB）。 */
  public static final int DEFAULT_MAX_BYTES = 64 * 1024;

  /** 上限下限：至少要能放下「头部 1 字节 + 尾部 1 字节」。 */
  public static final int MIN_MAX_BYTES = 2;

  public ShellToolProperties {
    timeout = (timeout == null) ? DEFAULT_TIMEOUT : timeout;
    if (timeout.isZero() || timeout.isNegative()) {
      throw new IllegalArgumentException("sableos.tools.shell.timeout 必须为正数，实际为 " + timeout);
    }
    stdoutMaxBytes = requireLimit("stdout-max-bytes", stdoutMaxBytes);
    stderrMaxBytes = requireLimit("stderr-max-bytes", stderrMaxBytes);
  }

  private static Integer requireLimit(String key, Integer value) {
    if (value == null) {
      return DEFAULT_MAX_BYTES;
    }
    if (value < MIN_MAX_BYTES) {
      throw new IllegalArgumentException(
          "sableos.tools.shell." + key + " 必须 ≥ " + MIN_MAX_BYTES + "，实际为 " + value);
    }
    return value;
  }
}
