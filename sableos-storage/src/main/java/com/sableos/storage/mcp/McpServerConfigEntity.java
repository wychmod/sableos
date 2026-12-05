package com.sableos.storage.mcp;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * {@code mcp_server_configs} 表的 JPA 映射（028，Flyway V16）。
 *
 * <p>表结构的唯一权威是 Flyway 双轨迁移脚本，本类只做映射，禁用 ddl-auto 改结构。 {@code name} 是全局唯一注册名，非自增主键； {@code
 * credential_ref} 只存受控引用（{@code env:} / {@code config:}），本表零明文密钥。
 */
@Entity
@Table(name = "mcp_server_configs")
public class McpServerConfigEntity {

  @Id
  @Column(name = "name", nullable = false, length = 64)
  private String name;

  @Column(name = "transport", nullable = false, length = 32)
  private String transport;

  @Column(name = "enabled", nullable = false)
  private boolean enabled;

  @Column(name = "command")
  private String command;

  @Column(name = "env_json", nullable = false)
  private String envJson;

  @Column(name = "url")
  private String url;

  @Column(name = "credential_ref", length = 255)
  private String credentialRef;

  @Column(name = "auth_header_name", nullable = false, length = 128)
  private String authHeaderName;

  @Column(name = "auth_scheme", nullable = false, length = 64)
  private String authScheme;

  @Column(name = "connect_timeout_ms", nullable = false)
  private int connectTimeoutMs;

  @Column(name = "read_timeout_ms", nullable = false)
  private int readTimeoutMs;

  @Column(name = "created_by", nullable = false, length = 128)
  private String createdBy;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  /** JPA 要求的无参构造。 */
  protected McpServerConfigEntity() {}

  public McpServerConfigEntity(
      String name,
      String transport,
      boolean enabled,
      String command,
      String envJson,
      String url,
      String credentialRef,
      String authHeaderName,
      String authScheme,
      int connectTimeoutMs,
      int readTimeoutMs,
      String createdBy,
      Instant createdAt,
      Instant updatedAt) {
    this.name = name;
    this.transport = transport;
    this.enabled = enabled;
    this.command = command;
    this.envJson = envJson;
    this.url = url;
    this.credentialRef = credentialRef;
    this.authHeaderName = authHeaderName;
    this.authScheme = authScheme;
    this.connectTimeoutMs = connectTimeoutMs;
    this.readTimeoutMs = readTimeoutMs;
    this.createdBy = createdBy;
    this.createdAt = createdAt;
    this.updatedAt = updatedAt;
  }

  public String getName() {
    return name;
  }

  public void setName(String name) {
    this.name = name;
  }

  public String getTransport() {
    return transport;
  }

  public void setTransport(String transport) {
    this.transport = transport;
  }

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  public String getCommand() {
    return command;
  }

  public void setCommand(String command) {
    this.command = command;
  }

  public String getEnvJson() {
    return envJson;
  }

  public void setEnvJson(String envJson) {
    this.envJson = envJson;
  }

  public String getUrl() {
    return url;
  }

  public void setUrl(String url) {
    this.url = url;
  }

  public String getCredentialRef() {
    return credentialRef;
  }

  public void setCredentialRef(String credentialRef) {
    this.credentialRef = credentialRef;
  }

  public String getAuthHeaderName() {
    return authHeaderName;
  }

  public void setAuthHeaderName(String authHeaderName) {
    this.authHeaderName = authHeaderName;
  }

  public String getAuthScheme() {
    return authScheme;
  }

  public void setAuthScheme(String authScheme) {
    this.authScheme = authScheme;
  }

  public int getConnectTimeoutMs() {
    return connectTimeoutMs;
  }

  public void setConnectTimeoutMs(int connectTimeoutMs) {
    this.connectTimeoutMs = connectTimeoutMs;
  }

  public int getReadTimeoutMs() {
    return readTimeoutMs;
  }

  public void setReadTimeoutMs(int readTimeoutMs) {
    this.readTimeoutMs = readTimeoutMs;
  }

  public String getCreatedBy() {
    return createdBy;
  }

  public void setCreatedBy(String createdBy) {
    this.createdBy = createdBy;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public void setCreatedAt(Instant createdAt) {
    this.createdAt = createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  public void setUpdatedAt(Instant updatedAt) {
    this.updatedAt = updatedAt;
  }
}
