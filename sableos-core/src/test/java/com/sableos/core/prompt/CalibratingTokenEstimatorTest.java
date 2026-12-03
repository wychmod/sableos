package com.sableos.core.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import com.sableos.core.tool.SableTool;
import com.sableos.core.tool.ToolResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 019 T010：启发式上界、未知模型保守倍率、缺失用量不污染校准、EMA 收敛与钳位。 */
class CalibratingTokenEstimatorTest {

  private static final String PROVIDER = "deepseek";
  private static final String MODEL = "deepseek-chat";

  private static ContextBudgetPolicy policy() {
    return ContextBudgetPolicy.defaults();
  }

  private static CalibratingTokenEstimator estimator(ContextBudgetPolicy policy) {
    return new CalibratingTokenEstimator(policy);
  }

  private static SableTool stubTool(String name, String description, String schema) {
    return new SableTool() {
      @Override
      public String getName() {
        return name;
      }

      @Override
      public String getDescription() {
        return description;
      }

      @Override
      public String getInputSchema() {
        return schema;
      }

      @Override
      public ToolResult execute(com.fasterxml.jackson.databind.JsonNode input) {
        return ToolResult.success("ok");
      }
    };
  }

  @Test
  @DisplayName("空文本估算为0，空白与标点按符号档计费")
  void emptyAndSymbols() {
    CalibratingTokenEstimator estimator = estimator(policy());
    assertThat(estimator.estimateRawHeuristic(null)).isZero();
    assertThat(estimator.estimateRawHeuristic("")).isZero();
    assertThat(estimator.estimateRawHeuristic("    ")).isGreaterThan(0);
    assertThat(estimator.estimateText(PROVIDER, MODEL, "")).isZero();
  }

  @Test
  @DisplayName("中文估算显著高于同长度ASCII，且都带单条消息固定开销")
  void chineseHigherThanAscii() {
    CalibratingTokenEstimator estimator = estimator(policy());
    String ascii = "abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyz";
    String chinese = "一二三四五六七八九十一二三四五六七八九十一二三四五六七八九十";
    int asciiRaw = estimator.estimateRawHeuristic(ascii);
    int chineseRaw = estimator.estimateRawHeuristic(chinese);

    assertThat(chineseRaw).isGreaterThan(asciiRaw);
    // 52 个汉字约 52/1.5 ≈ 35 token，加固定开销必须明显高于按 chars/4 的低估口径
    assertThat(chineseRaw).isGreaterThanOrEqualTo(20);
  }

  @Test
  @DisplayName("未知模型叠加额外保守倍率，显式声明窗口的模型不叠加")
  void unknownModelGetsExtraMultiplier() {
    ContextBudgetPolicy policy = policy();
    CalibratingTokenEstimator estimator = estimator(policy);
    String text = "每日天气日报需要抓取网页并汇总";

    int unknown = estimator.estimateText("nobody", "unknown-model", text);
    ContextBudgetPolicy declared =
        new ContextBudgetPolicy(
            8192,
            1024,
            0.25,
            1.10,
            1.20,
            1024,
            0.40,
            400,
            200,
            ContextBudgetPolicy.DEFAULT_REF_CACHE_TTL,
            true,
            0.70,
            4,
            2,
            512,
            Map.of(
                "declared-model", new ContextBudgetPolicy.ModelWindowOverride(32768, null, null)));
    CalibratingTokenEstimator declaredEstimator = estimator(declared);
    int declaredTokens = declaredEstimator.estimateText("nobody", "declared-model", text);

    assertThat(unknown).isGreaterThan(declaredTokens);
    assertThat(unknown).isGreaterThan(estimator.estimateRawHeuristic(text));
  }

  @Test
  @DisplayName("缺失真实用量时不更新校准状态，估算保持保守")
  void missingUsageDoesNotPoisonCalibration() {
    CalibratingTokenEstimator estimator = estimator(policy());
    String text = "长网页正文片段";

    estimator.recordActualUsage(PROVIDER, MODEL, 100, 0);
    estimator.recordActualUsage(PROVIDER, MODEL, 0, 120);
    estimator.recordActualUsage(PROVIDER, MODEL, -1, -1);

    assertThat(estimator.isCalibrated(PROVIDER, MODEL)).isFalse();
    assertThat(estimator.factorOf(PROVIDER, MODEL)).isEqualTo(1.0);
    assertThat(estimator.estimateText(PROVIDER, MODEL, text))
        .isEqualTo(estimator.estimateText(PROVIDER, MODEL, text));
  }

  @Test
  @DisplayName("真实用量偏高时EMA收敛，单次异常被上下界钳位")
  void calibratesWithEmaAndClamps() {
    CalibratingTokenEstimator estimator = estimator(policy());
    // 原始启发式约 100；真实约 130 → 观察比率 1.3，首次即取 1.3
    estimator.recordActualUsage(PROVIDER, MODEL, 100, 130);
    assertThat(estimator.isCalibrated(PROVIDER, MODEL)).isTrue();
    assertThat(estimator.factorOf(PROVIDER, MODEL))
        .isCloseTo(1.3, org.assertj.core.data.Offset.offset(0.0001));

    // 再灌一次极端值：观察比率 100 被钳到 3.0，EMA 拉向 3.0
    estimator.recordActualUsage(PROVIDER, MODEL, 100, 10_000);
    assertThat(estimator.factorOf(PROVIDER, MODEL)).isLessThanOrEqualTo(3.0);

    // 反向极端：观察比率 0.01 被钳到 0.85
    estimator.recordActualUsage(PROVIDER, MODEL, 100, 1);
    assertThat(estimator.factorOf(PROVIDER, MODEL)).isGreaterThanOrEqualTo(0.85);
  }

  @Test
  @DisplayName("工具schema估算覆盖名称、描述与入参结构")
  void toolSchemaEstimate() {
    CalibratingTokenEstimator estimator = estimator(policy());
    SableTool tool =
        stubTool(
            "web_fetch",
            "抓取网页并返回正文",
            "{\"type\":\"object\",\"properties\":{\"url\":{\"type\":\"string\"}}}");
    int estimate = estimator.estimateToolSchemas(PROVIDER, MODEL, List.of(tool));
    int textOnly = estimator.estimateText(PROVIDER, MODEL, "web_fetch");

    assertThat(estimate).isGreaterThan(textOnly);
    assertThat(estimator.estimateToolSchemas(PROVIDER, MODEL, List.of())).isZero();
    assertThat(estimator.estimateToolSchemas(PROVIDER, MODEL, null)).isZero();
  }
}
