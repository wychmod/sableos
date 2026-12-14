package com.sableos.core.skill;

/**
 * 050：Skill 包内参考资料超过单文件字节上限。
 *
 * <p><b>语义</b>：与 046 的 {@code ContextRuleFileTooLargeException} 同一取舍——<b>绝不返回截断内容</b>。半份参考资料
 * 比没有更危险：模型会按缺了一半的说明继续推理且无从察觉。读取侧按「上限 + 1」探测，恰好等于上限的资源仍可完整读取。
 *
 * <p>message 同时带相对路径与上限字节数，让模型/用户可以据此改读取范围（例如分次读取其它文件），而不是反复重试同一请求。
 *
 * @see com.sableos.core.context.ContextLoader#readBoundSkillResource(String, String, String)
 */
public final class SkillResourceTooLargeException extends RuntimeException {

  /** 固定原因码（子类异常族 {@link SkillResourceRejectedException} 不使用它，供调用方按类型判定）。 */
  public static final String REASON_CODE = "RESOURCE_TOO_LARGE";

  private static final long serialVersionUID = 1L;

  private final String relativePath;
  private final long maxBytes;

  /**
   * @param relativePath 请求的包内相对路径
   * @param maxBytes 本次生效的单资源字节上限
   */
  public SkillResourceTooLargeException(String relativePath, long maxBytes) {
    super(buildMessage(relativePath, maxBytes));
    this.relativePath = relativePath == null ? "" : relativePath;
    this.maxBytes = maxBytes;
  }

  /** 请求的包内相对路径。 */
  public String relativePath() {
    return relativePath;
  }

  /** 本次生效的单资源字节上限。 */
  public long maxBytes() {
    return maxBytes;
  }

  private static String buildMessage(String relativePath, long maxBytes) {
    return "Skill 包内参考资料超过单文件字节上限：path="
        + safe(relativePath)
        + " limit="
        + maxBytes
        + " bytes（本次读取已拒绝，未返回截断内容）";
  }

  /** CRLF 净化（保持 replaceAll 字面形态，findsecbugs 只认这种写法）。 */
  private static String safe(String value) {
    return (value == null) ? "" : value.replaceAll("[\r\n]", "_");
  }
}
