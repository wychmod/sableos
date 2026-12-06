package com.sableos.provider;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.provider.FinishReason;
import com.sableos.core.provider.ToolCallRequest;
import java.util.ArrayList;
import java.util.List;

/**
 * 工具调用完整性校验：名称非空白，参数必须是完整、无尾随垃圾的 JSON 对象。
 *
 * <p>部分 OpenAI 兼容端点对无参工具返回空串；仅在 {@link FinishReason#TOOL_CALLS} 且流已完整结束时归一为 {@code "{}"}。一旦终止原因为
 * {@link FinishReason#LENGTH}，任何工具调用都视为残缺。
 */
public final class ToolCallCompletenessValidator {

  private static final ObjectMapper STRICT =
      new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  /** 单条工具调用是否完整。 */
  public boolean isComplete(ToolCallRequest call, FinishReason finishReason) {
    if (call == null || call.name() == null || call.name().isBlank()) {
      return false;
    }
    if (finishReason == FinishReason.LENGTH) {
      return false;
    }
    String arguments = call.argumentsJson();
    if (arguments == null || arguments.isBlank()) {
      return finishReason == FinishReason.TOOL_CALLS;
    }
    return isJsonObject(arguments);
  }

  /** 全部工具调用是否完整。 */
  public boolean allComplete(List<ToolCallRequest> calls, FinishReason finishReason) {
    for (ToolCallRequest call : calls) {
      if (!isComplete(call, finishReason)) {
        return false;
      }
    }
    return true;
  }

  /** 归一化无参工具的空串参数；不合法条目保持原样，由调用方拒绝。 */
  public List<ToolCallRequest> normalize(List<ToolCallRequest> calls, FinishReason finishReason) {
    List<ToolCallRequest> normalized = new ArrayList<>(calls.size());
    for (ToolCallRequest call : calls) {
      if (call.argumentsJson() == null || call.argumentsJson().isBlank()) {
        boolean noArgsAllowed =
            finishReason == FinishReason.TOOL_CALLS
                && call.name() != null
                && !call.name().isBlank();
        normalized.add(noArgsAllowed ? new ToolCallRequest(call.id(), call.name(), "{}") : call);
      } else {
        normalized.add(call);
      }
    }
    return normalized;
  }

  private static boolean isJsonObject(String arguments) {
    try {
      JsonNode node = STRICT.readTree(arguments);
      return node != null && node.isObject();
    } catch (JsonProcessingException invalid) {
      return false;
    }
  }
}
