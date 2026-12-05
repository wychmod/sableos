package com.sableos.storage.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sableos.core.mcp.McpServerConfigStore;
import com.sableos.core.mcp.McpServerDefinition;
import com.sableos.core.mcp.McpServerSource;
import com.sableos.core.mcp.McpTransportType;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link McpServerConfigStore} 的 JPA 实现（028）。
 *
 * <p>{@code mcp_server_configs} 不含 {@code source} 列：凡从本表读出的定义一律归属 {@link McpServerSource#DATABASE}，
 * 写入时忽略调用方给出的 {@code source}。{@code env_json} 是 {@code Map<String, String>} 的 JSON 快照，解析失败降级为空 Map
 * 并留日志， 保证单列损坏不会让整条配置不可用。
 */
public class JpaMcpServerConfigStore implements McpServerConfigStore {

  private static final Logger LOG = LoggerFactory.getLogger(JpaMcpServerConfigStore.class);

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static final TypeReference<Map<String, String>> ENV_TYPE =
      new TypeReference<Map<String, String>>() {};

  private static final String EMPTY_ENV_JSON = "{}";

  private final McpServerConfigRepository repository;

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "确认误报：repository 是注入的 Spring Data 协作者，本类不暴露它也不返回其内部集合。"
              + "撤销条件：新增暴露该字段的 getter 或 public 字段。")
  public JpaMcpServerConfigStore(McpServerConfigRepository repository) {
    this.repository = Objects.requireNonNull(repository, "repository 不能为空");
  }

  @Override
  @Transactional(readOnly = true)
  public List<McpServerDefinition> listAll() {
    return repository.findAllByOrderByNameAsc().stream()
        .map(JpaMcpServerConfigStore::toDefinition)
        .toList();
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<McpServerDefinition> findByName(String name) {
    return repository.findById(name).map(JpaMcpServerConfigStore::toDefinition);
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public McpServerDefinition save(McpServerDefinition definition) {
    Objects.requireNonNull(definition, "definition 不能为空");
    String name = requireText(definition.name(), "name");
    Instant now = Instant.now();
    Instant createdAt = definition.createdAt() == null ? now : definition.createdAt();
    McpServerConfigEntity entity =
        repository
            .findById(name)
            .orElseGet(
                () -> {
                  McpServerConfigEntity created = new McpServerConfigEntity();
                  created.setName(name);
                  created.setCreatedAt(createdAt);
                  return created;
                });
    entity.setTransport(transportOf(definition));
    entity.setEnabled(definition.enabled());
    entity.setCommand(definition.command());
    entity.setEnvJson(writeEnv(definition.env()));
    entity.setUrl(definition.url());
    entity.setCredentialRef(definition.credentialRef());
    entity.setAuthHeaderName(definition.authHeaderName());
    entity.setAuthScheme(definition.authScheme());
    entity.setConnectTimeoutMs(definition.connectTimeoutMs());
    entity.setReadTimeoutMs(definition.readTimeoutMs());
    entity.setCreatedBy(nullToEmpty(definition.createdBy()));
    entity.setUpdatedAt(now);
    return toDefinition(repository.saveAndFlush(entity));
  }

  @Override
  @Transactional(rollbackFor = Exception.class)
  public boolean deleteByName(String name) {
    if (!repository.existsById(name)) {
      return false;
    }
    repository.deleteById(name);
    return true;
  }

  private static McpServerDefinition toDefinition(McpServerConfigEntity entity) {
    return new McpServerDefinition(
        entity.getName(),
        McpTransportType.parse(entity.getTransport()),
        entity.isEnabled(),
        entity.getCommand(),
        readEnv(entity.getName(), entity.getEnvJson()),
        entity.getUrl(),
        entity.getCredentialRef(),
        entity.getAuthHeaderName(),
        entity.getAuthScheme(),
        entity.getConnectTimeoutMs(),
        entity.getReadTimeoutMs(),
        McpServerSource.DATABASE,
        entity.getCreatedBy(),
        entity.getCreatedAt(),
        entity.getUpdatedAt());
  }

  private static String transportOf(McpServerDefinition definition) {
    McpTransportType transport =
        definition.transport() == null ? McpTransportType.STDIO : definition.transport();
    return transport.configValue();
  }

  private static String writeEnv(Map<String, String> env) {
    try {
      return MAPPER.writeValueAsString(env == null ? Map.of() : env);
    } catch (JsonProcessingException e) {
      throw new IllegalArgumentException("MCP 环境变量无法序列化", e);
    }
  }

  private static Map<String, String> readEnv(String serverName, String json) {
    if (json == null || json.isBlank()) {
      return Map.of();
    }
    try {
      Map<String, String> env = MAPPER.readValue(json, ENV_TYPE);
      return env == null ? Map.of() : Map.copyOf(env);
    } catch (JsonProcessingException e) {
      // 数据由本类写入；解析失败说明库被外部改坏。降级为空 Map 并留日志，参数必须净化 CR/LF。
      LOG.warn("MCP 环境变量 env_json 解析失败，按空配置处理：name={}", safe(serverName));
      return Map.of();
    }
  }

  private static String requireText(String value, String field) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(field + " 不能为空");
    }
    return value;
  }

  private static String nullToEmpty(String value) {
    return value == null ? "" : value;
  }

  private static String safe(String value) {
    return value == null ? "" : value.replaceAll("[\r\n]", "_");
  }
}
