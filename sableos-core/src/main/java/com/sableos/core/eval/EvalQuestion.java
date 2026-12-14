package com.sableos.core.eval;

import java.time.Duration;
import java.util.List;

/**
 * 一道固定评测题（059 FR-001）。
 *
 * <p>{@code id} 必须稳定：改了 id 等于换了一道题，历史对照会断裂。{@code sampleVersion} 是样本的人读版本标记， 运行期还会对实际复制进去的文件另算一次
 * {@code sha256}，两者都进报告。
 *
 * @param id 稳定编号（kebab-case）
 * @param title 人类可读标题
 * @param prompt 完整任务指令（评测不做多轮追问）
 * @param sampleVersion 样本版本标记
 * @param allowedTools 允许工具白名单（非空；写 / 外发类即使写进来也会被守卫拒绝）
 * @param fixtures 只读样本
 * @param expected 判定规则
 * @param maxIterations 迭代上限；{@code null} 表示取 Profile 默认值
 * @param timeoutMs 单题执行预算（毫秒）；正数
 */
public record EvalQuestion(
    String id,
    String title,
    String prompt,
    String sampleVersion,
    List<String> allowedTools,
    List<EvalFixture> fixtures,
    ExpectedOutcome expected,
    Integer maxIterations,
    long timeoutMs) {

  /** 单题默认执行预算。 */
  public static final long DEFAULT_TIMEOUT_MS = 120_000L;

  /** 单题执行预算的硬上限（10 分钟）。 */
  public static final long MAX_TIMEOUT_MS = 600_000L;

  public EvalQuestion {
    id = id == null ? "" : id.trim();
    title = title == null ? "" : title;
    prompt = prompt == null ? "" : prompt;
    sampleVersion = sampleVersion == null ? "" : sampleVersion.trim();
    allowedTools = allowedTools == null ? List.of() : List.copyOf(allowedTools);
    fixtures = fixtures == null ? List.of() : List.copyOf(fixtures);
    timeoutMs = timeoutMs <= 0L ? DEFAULT_TIMEOUT_MS : Math.min(timeoutMs, MAX_TIMEOUT_MS);
  }

  /** 单题执行预算的 {@link Duration} 视图。 */
  public Duration timeout() {
    return Duration.ofMillis(timeoutMs);
  }
}
