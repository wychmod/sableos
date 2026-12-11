package com.sableos.core.interaction;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.filechange.UnifiedDiffGenerator;
import com.sableos.core.security.SensitiveDataSanitizer;
import java.util.Optional;

/**
 * 042：审批挂起时的限长、脱敏 diff 预览。
 *
 * <p>三个不变量（任一不成立都会让「审批人看到的」与「批准绑定的」不是同一份东西）：
 *
 * <ol>
 *   <li><b>指纹与 025 绑定串同源</b>：{@link #diffFingerprint()} 由同一份 {@code (displayPath, before, after)}
 *       渲染出的 diff 计算，与 {@code ApprovalBinding#approvedDiffSha256()} 同值；
 *   <li><b>先脱敏再截断</b>：反过来可能把一段凭据截成两半，半截凭据未必命中脱敏正则；
 *   <li><b>截断可识别</b>：超限时保留 {@link UnifiedDiffGenerator#TRUNCATION_MARKER} 并以 {@link #truncated()}
 *       对外明示。
 * </ol>
 *
 * <p><b>预览不参与批准判定</b>：判定仍只读 {@code targetVersion} / {@code paramsHash} / {@code resolvedTarget} 三列。
 * 预览是展示辅助，即使被篡改也只会误导人眼，不会放宽执行边界。
 *
 * @param diffPreview 脱敏 + 截断后的 diff 文本
 * @param truncated 预览是否被截断（体积超上限）
 * @param redacted 脱敏是否真的替换了内容（无命中时为 false，避免前端对干净 diff 也标「已隐藏」）
 * @param diffFingerprint 按原始 diff 计算的 SHA-256，与 025 绑定串的 {@code #} 分量同值
 */
public record ApprovalPreview(
    String diffPreview, boolean truncated, boolean redacted, String diffFingerprint) {

  /** 预览缺省字节上限：与 {@code sableos.filechange.max-diff-preview-bytes} 默认值一致。 */
  public static final int DEFAULT_MAX_BYTES = 8192;

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final String FIELD_DIFF_PREVIEW = "diffPreview";
  private static final String FIELD_TRUNCATED = "diffPreviewTruncated";
  private static final String FIELD_REDACTED = "diffPreviewRedacted";
  private static final String FIELD_FINGERPRINT = "diffFingerprint";

  public ApprovalPreview {
    diffPreview = diffPreview == null ? "" : diffPreview;
    diffFingerprint = diffFingerprint == null ? "" : diffFingerprint;
  }

  /**
   * 由写前 / 写后全文构造预览。
   *
   * @param displayPath diff 头部展示用的文件名（不含目录），与 025 提交器同一口径
   * @param before 写前全文，{@code null} 表示文件不存在
   * @param after 写后全文，{@code null} 表示删除
   * @param sanitizer 脱敏器；{@code null} 时按「无配置密钥」处理
   * @param maxBytes 预览字节上限；非正数时取 {@link #DEFAULT_MAX_BYTES}
   */
  public static ApprovalPreview create(
      String displayPath,
      String before,
      String after,
      SensitiveDataSanitizer sanitizer,
      int maxBytes) {
    String diff = UnifiedDiffGenerator.render(displayPath, before, after);
    // 指纹按原始 diff 算：脱敏会改写文本，用它算出来的指纹与 025 绑定串对不上。
    String fingerprint = UnifiedDiffGenerator.fingerprintFromDiff(diff, after);
    SensitiveDataSanitizer effective =
        sanitizer == null ? new SensitiveDataSanitizer(java.util.List.of()) : sanitizer;
    SensitiveDataSanitizer.SanitizeResult sanitized = effective.sanitize(diff);
    int limit = maxBytes > 0 ? maxBytes : DEFAULT_MAX_BYTES;
    String preview = UnifiedDiffGenerator.truncatePreview(sanitized.text(), limit);
    boolean truncated = preview.length() != sanitized.text().length();
    return new ApprovalPreview(preview, truncated, sanitized.redacted(), fingerprint);
  }

  /**
   * 从审批载荷 JSON 里读出预览；没有预览字段时返回空。
   *
   * <p>容错优先：旧载荷（裸 {@code ResolvedTarget}）与非法 JSON 都返回空，由调用方按「无预览」处理——展示层不能因为 一段历史载荷解析不出来就打不开抽屉。
   *
   * @param payloadJson {@code run_interactions.prompt_payload_json} 的原文
   */
  public static Optional<ApprovalPreview> fromPayload(String payloadJson) {
    if (payloadJson == null || payloadJson.isBlank()) {
      return Optional.empty();
    }
    try {
      JsonNode node = MAPPER.readTree(payloadJson);
      if (node == null || !node.isObject() || !node.hasNonNull(FIELD_DIFF_PREVIEW)) {
        return Optional.empty();
      }
      return Optional.of(
          new ApprovalPreview(
              node.path(FIELD_DIFF_PREVIEW).asText(""),
              node.path(FIELD_TRUNCATED).asBoolean(false),
              node.path(FIELD_REDACTED).asBoolean(false),
              node.path(FIELD_FINGERPRINT).asText("")));
    } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
      return Optional.empty();
    }
  }
}
