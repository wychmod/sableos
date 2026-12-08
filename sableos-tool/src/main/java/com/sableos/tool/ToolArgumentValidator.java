package com.sableos.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * {@code @Tool} 入参的契约前置校验（037 US2 / FR-002、FR-004）。
 *
 * <p><b>为什么需要</b>：Spring AI 的 schema 只是发给模型的说明书，调用侧并不强制。缺必填参数时框架会把 {@code null} 直接塞进方法参数，工具里再
 * {@code Path.of(null)} 就变成一条 {@code 工具执行异常：null} 的裸 NPE——模型既看不出 错在哪个参数，也 不知道该怎么改。本类在调用前按<b>注册的
 * schema</b> 做一次校验，把问题变成可定位的失败结果。
 *
 * <p><b>只做两类判断</b>（其余交给 Jackson，避免误伤模型的合法写法）：
 *
 * <ul>
 *   <li>{@code required} 里的参数必须出现且非 null；
 *   <li>{@code integer} / {@code array} / {@code object}
 *       三类声明过的参数，值必须能<em>合理地</em>解释成该类型。整数接受数值与可解析的 数字字符串（模型常把数字写成 {@code "10"}），拒绝小数、布尔、数组与对象；数组 /
 *       对象不做强制转换。
 * </ul>
 *
 * <p>字符串不做类型判断：{@code content: 123} 这类强制转换无害，拒绝它只会让模型多绕一轮。
 *
 * <p><b>有意的行为收紧（与 schema 对齐，不是回归）</b>：schema 里声明为必填的参数一旦显式传 {@code null} 也算缺参——{@code edit_file} 省略
 * {@code newString} 不会再被静默当成「删除这段」、{@code write_file} 传 {@code content: null}
 * 不会再被当成空串清空文件。这两条此前只是实现里的宽松兜底，模型从 schema 读不到、也预测不到； 现在按声明的契约失败并点名参数。{@code multi_edit} 的 {@code
 * Edit.newString} 不受影响（它不是 tool 参数级的 required）。
 */
final class ToolArgumentValidator {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private ToolArgumentValidator() {}

  /**
   * 返回第一条违规说明；空表示参数满足 schema。
   *
   * <p>schema 本身解析失败时同样返回说明——注册信息坏了也是可定位的契约问题，不能默默放行。
   */
  static Optional<String> validate(String toolName, String inputSchema, JsonNode input) {
    if (inputSchema == null || inputSchema.isBlank()) {
      return Optional.empty();
    }
    JsonNode schema;
    try {
      schema = MAPPER.readTree(inputSchema);
    } catch (JsonProcessingException e) {
      // 只捕获 readTree 真正会抛的受检异常：注册的 schema 坏了也是可定位的契约问题，不能默默放行。
      return Optional.of("工具参数校验失败（" + toolName + "）：注册的 inputSchema 不是合法 JSON");
    }
    if (schema == null || !schema.isObject()) {
      return Optional.empty();
    }
    List<String> problems = new ArrayList<>();
    JsonNode required = schema.get("required");
    if (required != null && required.isArray()) {
      for (JsonNode name : required) {
        String key = name.asText();
        if (input == null || !input.has(key) || input.get(key).isNull()) {
          problems.add("缺少必填参数：" + key);
        }
      }
    }
    JsonNode properties = schema.get("properties");
    if (properties != null && properties.isObject() && input != null) {
      properties
          .fields()
          .forEachRemaining(
              entry ->
                  typeProblem(entry.getKey(), entry.getValue(), input).ifPresent(problems::add));
    }
    if (problems.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of("工具参数不合法（" + toolName + "）：" + String.join("；", problems));
  }

  /** 单参数的期望类型与实际类型不符时给出说明；字符串与非结构类型不判断。 */
  private static Optional<String> typeProblem(String name, JsonNode declaration, JsonNode input) {
    JsonNode value = input.get(name);
    if (value == null || value.isNull() || declaration == null) {
      return Optional.empty();
    }
    String type = declaration.path("type").asText("");
    switch (type) {
      case "integer":
        if (!integerLike(value)) {
          return Optional.of(name + " 应为整数，实际为 " + describe(value));
        }
        return Optional.empty();
      case "array":
        if (!value.isArray()) {
          return Optional.of(name + " 应为数组，实际为 " + describe(value));
        }
        return Optional.empty();
      case "object":
        if (!value.isObject()) {
          return Optional.of(name + " 应为对象，实际为 " + describe(value));
        }
        return Optional.empty();
      default:
        return Optional.empty();
    }
  }

  /** 整数口径：整数值 JSON 数字，或可解析为 long 的字符串；小数一律视为类型错误。 */
  private static boolean integerLike(JsonNode value) {
    if (value.isIntegralNumber()) {
      return true;
    }
    if (value.isTextual()) {
      try {
        Long.parseLong(value.asText().trim());
        return true;
      } catch (NumberFormatException e) {
        return false;
      }
    }
    return false;
  }

  /** 描述实际值：带类型的简短形态，不倾倒整段内容。 */
  private static String describe(JsonNode value) {
    String raw = value.isContainerNode() ? value.toString() : value.asText();
    String clipped = raw.length() > 40 ? raw.substring(0, 40) + "…" : raw;
    return clipped + "（" + value.getNodeType().name().toLowerCase(java.util.Locale.ROOT) + "）";
  }
}
