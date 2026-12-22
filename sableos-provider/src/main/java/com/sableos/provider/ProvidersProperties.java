package com.sableos.provider;

import com.sableos.core.provider.ModelCapability;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * 全局 provider 清单（{@code sableos.providers}；契约见 contracts/provider-config.md）。
 *
 * <p>空清单合法——无 key 环境与 CI 可正常启动；任何违规由 {@link #validate()} 在启动装配期 直接失败并点名该 provider，不存在「静默跳过某个
 * provider」。
 */
@ConfigurationProperties(prefix = "sableos")
public record ProvidersProperties(List<Provider> providers) {

  static final String TYPE_OPENAI = "openai";
  static final String TYPE_DASHSCOPE = "dashscope";

  /** 第 27 节的确定性 mock provider：不连模型、不需要 key，专供无 key 全链路自测与演示。 */
  static final String TYPE_MOCK = "mock";

  public ProvidersProperties {
    providers = (providers == null) ? List.of() : List.copyOf(providers);
  }

  /** 启动期校验：违规即抛点名异常（启动失败快）。 */
  public void validate() {
    Set<String> seen = new HashSet<>();
    for (int index = 0; index < providers.size(); index++) {
      Provider provider = providers.get(index);
      String name = provider.name();
      if (name == null || name.isBlank()) {
        throw new IllegalArgumentException("providers[" + index + "] 的 name 不能为空");
      }
      if (!seen.add(name)) {
        throw new IllegalArgumentException("provider 名重复：" + name);
      }
      String where = "provider '" + name + "'";
      String type = provider.effectiveType();
      if (!TYPE_OPENAI.equals(type) && !TYPE_DASHSCOPE.equals(type) && !TYPE_MOCK.equals(type)) {
        throw new IllegalArgumentException(
            where + " 的 type 非法：" + provider.type() + "（仅支持 openai | dashscope | mock）");
      }
      if (TYPE_MOCK.equals(type)) {
        // mock 是第 27 节的无 key 自测 provider：既不需要凭证，也没有网络端点可校验。
        continue;
      }
      String apiKey = provider.apiKey();
      if (apiKey == null || apiKey.isBlank()) {
        throw new IllegalArgumentException(where + " 的 api-key 不能为空（应经环境变量占位注入）");
      }
      if (apiKey.contains("${")) {
        throw new IllegalArgumentException(where + " 的 api-key 含未展开的 ${（视为漏配环境变量）");
      }
      boolean baseUrlMissing = provider.baseUrl() == null || provider.baseUrl().isBlank();
      if (TYPE_OPENAI.equals(type) && baseUrlMissing) {
        throw new IllegalArgumentException(where + " 为 openai 型，必须提供 base-url");
      }
    }
    for (Provider provider : providers) {
      validateModels(provider);
    }
  }

  /** 校验 {@code models} 段：模型名非空、窗口与输出为正整数且输出小于窗口。 */
  private static void validateModels(Provider provider) {
    for (Map.Entry<String, ModelConfig> entry : provider.models().entrySet()) {
      String model = entry.getKey();
      ModelConfig config = entry.getValue();
      if (model == null || model.isBlank()) {
        throw new IllegalArgumentException("provider '" + provider.name() + "' 的 models 中存在空模型名");
      }
      if (config == null) {
        continue;
      }
      if (config.contextWindowTokens() != null && config.contextWindowTokens() <= 0) {
        throw new IllegalArgumentException(
            "provider '" + provider.name() + "' 模型 '" + model + "' 的 context-window-tokens 必须大于 0");
      }
      if (config.maxOutputTokens() != null && config.maxOutputTokens() <= 0) {
        throw new IllegalArgumentException(
            "provider '" + provider.name() + "' 模型 '" + model + "' 的 max-output-tokens 必须大于 0");
      }
      // 按「显式配置 > 内置基线 > 保守兜底」合并后再校验：只覆写窗口或只覆写输出时，
      // 继承来的另一半同样可能让 max-output-tokens >= context-window-tokens。
      ModelCapability baseline = BuiltinModelCapabilities.builtin(provider.effectiveType(), model);
      ModelCapability merged =
          baseline != null ? baseline : BuiltinModelCapabilities.fallback(provider.effectiveType());
      int mergedWindow =
          config.contextWindowTokens() != null
              ? config.contextWindowTokens()
              : merged.contextWindowTokens();
      int mergedMaxOutput =
          config.maxOutputTokens() != null ? config.maxOutputTokens() : merged.maxOutputTokens();
      if (mergedMaxOutput >= mergedWindow) {
        throw new IllegalArgumentException(
            "provider '"
                + provider.name()
                + "' 模型 '"
                + model
                + "' 的 max-output-tokens 必须小于 context-window-tokens"
                + "（合并后 "
                + mergedMaxOutput
                + " >= "
                + mergedWindow
                + "）");
      }
    }
  }

  /**
   * 单条 provider 声明。
   *
   * @param models 020 起可选的按模型能力覆写；省略时全部走内置基线或保守兜底
   * @param defaultModel 可选默认模型名；供轻命令行/实例化在未显式给 model 时解析
   */
  @edu.umd.cs.findbugs.annotations.SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "确认误报：构造器把 models 折成 LinkedHashMap 副本（仅纳入自身），Spring Boot 配置绑定需要读访问器；"
              + "不可变性与 @ConfigurationProperties 的访问语义一致。撤销条件：改为保存并返回外部可变 Map。")
  public record Provider(
      String name,
      String type,
      String apiKey,
      String baseUrl,
      Map<String, ModelConfig> models,
      String defaultModel) {

    @ConstructorBinding
    public Provider {
      models = (models == null) ? Map.of() : new LinkedHashMap<>(models);
      defaultModel = (defaultModel == null) ? "" : defaultModel.trim();
    }

    /** 兼容 020 的 5 参构造（无默认模型）。 */
    public Provider(
        String name, String type, String apiKey, String baseUrl, Map<String, ModelConfig> models) {
      this(name, type, apiKey, baseUrl, models, "");
    }

    /** 兼容旧 4 参构造（无能力覆写）。 */
    public Provider(String name, String type, String apiKey, String baseUrl) {
      this(name, type, apiKey, baseUrl, Map.of(), "");
    }

    /** 有效协议类型：缺省 openai。 */
    public String effectiveType() {
      return (type == null || type.isBlank()) ? TYPE_OPENAI : type.trim();
    }
  }

  /**
   * 单个模型的能力覆写（每个字段可空，null 表示继承内置基线或保守兜底）。
   *
   * @param contextWindowTokens 上下文窗口；{@code > 0}
   * @param maxOutputTokens 最大输出；{@code > 0} 且小于窗口
   * @param supportsStreamingText 是否支持正文增量
   * @param supportsNativeToolCalling 是否支持原生结构化工具往返
   * @param supportsCacheUsage 是否可能回传缓存用量
   */
  public record ModelConfig(
      Integer contextWindowTokens,
      Integer maxOutputTokens,
      Boolean supportsStreamingText,
      Boolean supportsNativeToolCalling,
      Boolean supportsCacheUsage) {}
}
