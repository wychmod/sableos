package com.sableos.knowledge;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.agent.ToolExecutionContext;
import com.sableos.core.knowledge.KnowledgeBackend;
import com.sableos.core.knowledge.KnowledgeBindingService;
import com.sableos.core.knowledge.KnowledgeDegradeReason;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import com.sableos.core.knowledge.KnowledgeHashes;
import com.sableos.core.knowledge.KnowledgeHit;
import com.sableos.core.knowledge.KnowledgeSearchRequest;
import com.sableos.core.knowledge.KnowledgeSearchResult;
import com.sableos.core.tool.SideEffectClass;
import com.sableos.core.tool.ToolAttributes;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * {@code retrieve_knowledge}：只在当前 Agent 显式绑定的知识库内检索。
 *
 * <p>输出首行是机读结果摘要（含 {@code hitCount} / {@code degraded}），正文逐条给出稳定引用 {@code
 * [kbId:docPath#chunkIndex]}。大结果继续走 019 的统一工具结果预算，超阈值时由 PromptBuilder 生成 {@code
 * ToolResultRef}；本类不再复制第二个裁剪实现。
 */
public class KnowledgeTools {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final KnowledgeBackend backend;
  private final KnowledgeBindingService bindings;
  private final int defaultTopK;
  private final int maxTopK;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：KnowledgeBackend 是 Boot 注入的共享协作者，本类只调用其方法、不返回该字段，也不修改其内部状态。"
              + "撤销条件：新增返回 backend 的访问器或在本类替换 backend 引用。")
  public KnowledgeTools(
      KnowledgeBackend backend, KnowledgeBindingService bindings, int defaultTopK, int maxTopK) {
    this.backend = backend;
    this.bindings = bindings;
    this.defaultTopK = Math.max(1, defaultTopK);
    this.maxTopK = Math.max(this.defaultTopK, maxTopK);
  }

  @Tool(name = "retrieve_knowledge", description = "在当前 Agent 已绑定的知识库中做关键词与语义混合检索")
  @ToolAttributes(
      readOnly = true,
      parallelizable = true,
      sideEffectClass = SideEffectClass.READ_ONLY)
  public String retrieveKnowledge(
      @ToolParam(required = true, description = "要检索的问题") String query,
      @ToolParam(description = "知识库 ID；省略时检索当前 Agent 绑定的全部知识库") String kbId,
      @ToolParam(description = "返回条数，默认 5，最多 20") Integer topK) {
    String agent = ToolExecutionContext.agentName();
    if (agent == null || agent.isBlank()) {
      throw new KnowledgeException(
          KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_BOUND, "当前无 Agent 上下文，拒绝检索知识库");
    }
    Set<String> bound = bindings.boundKnowledgeBases(agent);
    if (bound.isEmpty()) {
      throw new KnowledgeException(
          KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_BOUND, "当前 Agent 未绑定任何知识库");
    }
    List<String> targets = resolveTargets(kbId, bound);
    int effectiveTopK =
        new KnowledgeSearchRequest(targets.get(0), query, topK).effectiveTopK(defaultTopK, maxTopK);

    List<KnowledgeHit> hits = new ArrayList<>();
    boolean degraded = false;
    KnowledgeDegradeReason reason = null;
    String generationId = null;
    for (String target : targets) {
      KnowledgeSearchResult result =
          backend.search(new KnowledgeSearchRequest(target, query, effectiveTopK));
      hits.addAll(result.hits());
      if (result.degraded()) {
        degraded = true;
        if (reason == null) {
          reason = result.degradeReason();
        }
      }
      if (generationId == null) {
        generationId = result.generationId();
      }
    }
    hits.sort(
        Comparator.comparingDouble(KnowledgeHit::score)
            .reversed()
            .thenComparing(hit -> hit.chunk().citation(), String.CASE_INSENSITIVE_ORDER));
    if (hits.size() > effectiveTopK) {
      hits = new ArrayList<>(hits.subList(0, effectiveTopK));
    }
    return render(agent, targets, query, effectiveTopK, generationId, degraded, reason, hits);
  }

  private List<String> resolveTargets(String kbId, Set<String> bound) {
    if (kbId != null && !kbId.isBlank()) {
      String normalized = kbId.trim();
      if (!bound.contains(normalized)) {
        throw new KnowledgeException(
            KnowledgeErrorCode.KNOWLEDGE_BASE_NOT_BOUND, "当前 Agent 未绑定该知识库");
      }
      return List.of(normalized);
    }
    return bound.stream().sorted().toList();
  }

  private String render(
      String agent,
      List<String> targets,
      String query,
      int effectiveTopK,
      String generationId,
      boolean degraded,
      KnowledgeDegradeReason reason,
      List<KnowledgeHit> hits) {
    Map<String, Object> summary = new LinkedHashMap<>();
    summary.put("kbId", targets.size() == 1 ? targets.get(0) : null);
    summary.put("kbIds", targets);
    summary.put("agent", agent);
    summary.put("queryHash", KnowledgeHashes.sha256Hex(query));
    summary.put("topK", effectiveTopK);
    summary.put("hitCount", hits.size());
    summary.put("degraded", degraded);
    summary.put("degradeReason", reason == null ? null : reason.name());
    summary.put("generationId", generationId);

    StringBuilder out = new StringBuilder(256 + hits.size() * 512);
    out.append(toJson(summary)).append('\n');
    if (hits.isEmpty()) {
      out.append("没有命中知识库片段\n");
    } else {
      for (KnowledgeHit hit : hits) {
        appendHit(out, hit);
      }
    }
    if (degraded) {
      out.append("degraded=true reason=")
          .append(
              reason == null ? KnowledgeDegradeReason.EMBEDDING_UNAVAILABLE.name() : reason.name())
          .append('\n');
    }
    return out.toString();
  }

  private void appendHit(StringBuilder out, KnowledgeHit hit) {
    out.append(hit.chunk().citation()).append('\n');
    if (!hit.chunk().headingPath().isBlank()) {
      out.append("heading: ").append(hit.chunk().headingPath()).append('\n');
    }
    out.append("lines: ").append(hit.chunk().lineRange());
    if (!hit.chunk().pageRange().isBlank()) {
      out.append(" pages: ").append(hit.chunk().pageRange());
    }
    out.append('\n');
    // 不在这里二次截断：完整文本原样返回，超上下文预算时由 019 统一登记 ToolResultRef 并保留可回查原文。
    out.append(hit.chunk().content()).append('\n');
    out.append("score=").append(String.format(java.util.Locale.ROOT, "%.8f", hit.score()));
    if (!hit.explanation().isBlank()) {
      out.append(" ").append(hit.explanation());
    }
    out.append('\n');
  }

  private static String toJson(Map<String, Object> value) {
    try {
      return MAPPER.writeValueAsString(value);
    } catch (JsonProcessingException impossible) {
      throw new IllegalStateException("知识检索摘要序列化失败", impossible);
    }
  }
}
