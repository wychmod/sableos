package com.sableos.persona;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.agent.AgentLoader;
import com.sableos.core.agent.AgentStore;
import com.sableos.core.profile.Profile;
import com.sableos.core.security.DefaultAccessAuthorizer;
import com.sableos.core.security.Principal;
import com.sableos.core.security.PrincipalType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 062 US1-US3：查询排序、内置只读、鉴权与 copy-in 完全解耦。 */
class PersonaServiceTest {

  @TempDir Path root;

  @Test
  @DisplayName("列表合并内置与自定义，按 source/category/id 稳定排序并支持过滤")
  void listsAndFiltersWithStableOrder() {
    PersonaService service = localService(true);
    service.create(
        Principal.ANONYMOUS,
        new PersonaDraft(
            "alpha-reviewer",
            "Alpha Reviewer",
            "aaa",
            "custom alpha reviewer",
            List.of("alpha"),
            1,
            List.of("read_file"),
            Map.of(),
            "# Alpha"));
    service.create(
        Principal.ANONYMOUS,
        new PersonaDraft(
            "zeta-reviewer",
            "Zeta Reviewer",
            "zzz",
            "custom zeta reviewer",
            List.of("zeta"),
            1,
            List.of("read_file"),
            Map.of(),
            "# Zeta"));

    PersonaListing all = service.list(Principal.ANONYMOUS, PersonaQuery.all());
    List<Persona> items = all.items();

    assertThat(items).hasSize(14);
    assertThat(items.subList(0, 12)).allMatch(item -> item.source() == PersonaSource.BUILTIN);
    assertThat(items.subList(12, 14))
        .extracting(Persona::id)
        .containsExactly("alpha-reviewer", "zeta-reviewer");
    assertThat(items)
        .isSortedAccordingTo(
            java.util.Comparator.comparing(Persona::source)
                .thenComparing(persona -> persona.category().toLowerCase(java.util.Locale.ROOT))
                .thenComparing(Persona::id));

    assertThat(
            service
                .list(Principal.ANONYMOUS, new PersonaQuery(PersonaSource.CUSTOM, null, null))
                .items())
        .extracting(Persona::id)
        .containsExactly("alpha-reviewer", "zeta-reviewer");
    assertThat(
            service
                .list(Principal.ANONYMOUS, new PersonaQuery(null, "engineering", "review"))
                .items())
        .extracting(Persona::id)
        .contains("code-reviewer")
        .doesNotContain("zeta-reviewer");
    assertThat(service.list(Principal.ANONYMOUS, new PersonaQuery(null, null, "alpha")).items())
        .extracting(Persona::id)
        .containsExactly("alpha-reviewer");
  }

  @Test
  @DisplayName("内置预设不可更新或删除，同 id 创建被拒绝")
  void protectsBuiltinPresets() {
    PersonaService service = localService(true);
    PersonaDraft conflict = PersonaTestFixtures.draft("software-engineer");
    PersonaDraft replacement = PersonaTestFixtures.draft("code-reviewer");

    assertThatThrownBy(() -> service.create(Principal.ANONYMOUS, conflict))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.PERSONA_ID_CONFLICT);
    assertThatThrownBy(() -> service.update(Principal.ANONYMOUS, "code-reviewer", replacement))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.BUILTIN_READONLY);
    assertThatThrownBy(() -> service.delete(Principal.ANONYMOUS, "code-reviewer"))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.BUILTIN_READONLY);
    assertThat(service.get(Principal.ANONYMOUS, "code-reviewer").readonly()).isTrue();
  }

  @Test
  @DisplayName("enforced 鉴权要求读取已认证、写入管理员")
  void enforcesReadAndWriteRoles() {
    PersonaService service = authenticatedService(true);
    Principal user = new Principal("user-1", PrincipalType.USER, Set.of(), Set.of());
    Principal admin = new Principal("admin-1", PrincipalType.ADMIN, Set.of(), Set.of());

    assertThatThrownBy(() -> service.list(Principal.ANONYMOUS, PersonaQuery.all()))
        .isInstanceOf(com.sableos.core.security.UnauthenticatedException.class);
    assertThat(service.list(user, PersonaQuery.all()).items()).hasSize(12);
    assertThatThrownBy(() -> service.create(user, PersonaTestFixtures.draft("user-created")))
        .isInstanceOf(com.sableos.core.security.ForbiddenException.class);
    assertThat(service.create(admin, PersonaTestFixtures.draft("admin-created")).id())
        .isEqualTo("admin-created");
  }

  @Test
  @DisplayName("写入禁用时所有自定义写操作返回稳定原因码")
  void rejectsWritesWhenDisabled() {
    PersonaService service = localService(false);

    assertThatThrownBy(
            () ->
                service.create(Principal.ANONYMOUS, PersonaTestFixtures.draft("disabled-persona")))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.CUSTOM_WRITE_DISABLED);
  }

  @Test
  @DisplayName("预览零写盘，正式实例化后源人格更新与删除均不改变 Agent 字节")
  void copyInIsFullyDecoupled() throws IOException {
    PersonaService service = localService(true);
    PersonaDraft draft =
        new PersonaDraft(
            "p-custom",
            "Custom Persona",
            "team",
            "自定义人格",
            List.of("copy-in"),
            1,
            List.of("read_file", "ghost_tool"),
            Map.of("max_iterations", 8, "temperature", 0.2),
            "# 原始正文\n\n执行自定义任务。");
    service.create(Principal.ANONYMOUS, draft);

    PersonaInstantiator instantiator = new PersonaInstantiator(Set.of("read_file"));
    PersonaService instantiateService = service(instantiator, true);
    PersonaInstantiateRequest previewRequest =
        new PersonaInstantiateRequest(
            "a-from-p", new PersonaProviderSelection("mock", "mock-model"), null, null, true);

    PersonaInstantiation preview =
        instantiateService.instantiate(Principal.ANONYMOUS, "p-custom", previewRequest);

    assertThat(preview.previewOnly()).isTrue();
    assertThat(preview.created()).isFalse();
    assertThat(preview.warnings()).containsExactly("tool not registered: ghost_tool");
    assertThat(root.resolve("agents").resolve("a-from-p")).doesNotExist();

    PersonaInstantiation created =
        instantiateService.instantiate(
            Principal.ANONYMOUS,
            "p-custom",
            new PersonaInstantiateRequest(
                "a-from-p", new PersonaProviderSelection("mock", "mock-model"), null, null, false));

    assertThat(created.created()).isTrue();
    Path agentFile = root.resolve("agents").resolve("a-from-p").resolve("AGENT.md");
    assertThat(agentFile).isRegularFile();
    String beforeHash = PersonaTestFixtures.sha256(agentFile);
    assertThat(PersonaTestFixtures.utf8(agentFile))
        .contains("# 原始正文", "instantiated-from: CUSTOM:p-custom");

    PersonaDraft updated =
        new PersonaDraft(
            "p-custom",
            "Custom Persona v2",
            "team",
            "修改后摘要",
            List.of("copy-in", "v2"),
            2,
            List.of("shell"),
            Map.of("max_iterations", 2),
            "# 修改后正文\n\n不应进入既有 Agent。");
    instantiateService.update(Principal.ANONYMOUS, "p-custom", updated);
    assertThat(PersonaTestFixtures.sha256(agentFile)).isEqualTo(beforeHash);

    instantiateService.delete(Principal.ANONYMOUS, "p-custom");
    assertThat(PersonaTestFixtures.sha256(agentFile)).isEqualTo(beforeHash);
    assertThat(PersonaTestFixtures.utf8(agentFile))
        .contains("# 原始正文")
        .doesNotContain("修改后正文")
        .doesNotContain("persona_id");

    Profile profile = agentLoader().deriveProfile(agentFile.getParent());
    assertThat(profile.name()).isEqualTo("a-from-p");
    assertThat(profile.provider().name()).isEqualTo("mock");
    assertThat(profile.provider().model()).isEqualTo("mock-model");
    assertThat(profile.tools()).containsExactly("read_file", "ghost_tool");

    assertThatThrownBy(
            () ->
                instantiateService.instantiate(
                    Principal.ANONYMOUS,
                    "general-assistant",
                    new PersonaInstantiateRequest(
                        "a-from-p",
                        new PersonaProviderSelection("mock", "mock-model"),
                        null,
                        null,
                        false)))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.AGENT_ALREADY_EXISTS);
  }

  @Test
  @DisplayName("实例化要求显式 provider；缺失时磁盘零写入")
  void instantiateRequiresProviderWithoutWriting() {
    PersonaService service = localService(true);

    assertThatThrownBy(
            () ->
                service.instantiate(
                    Principal.ANONYMOUS,
                    "general-assistant",
                    new PersonaInstantiateRequest("agent-no-provider", null, null, null, false)))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.PROVIDER_REQUIRED);
    assertThat(root.resolve("agents").resolve("agent-no-provider")).doesNotExist();
  }

  @Test
  @DisplayName("实例化拒绝 agents/<name> 符号链接，映射 SYMLINK_ESCAPE 且外部零写入")
  void instantiateRejectsSymlinkedAgentDirectory() throws Exception {
    PersonaService service = localService(true);
    Path agents = Files.createDirectories(root.resolve("agents"));
    Path outside = Files.createTempDirectory("sableos-persona-outside-");
    outside.toFile().deleteOnExit();
    Path outsideDefinition = outside.resolve("AGENT.md");
    Files.writeString(outsideDefinition, "sentinel");
    try {
      Files.createSymbolicLink(agents.resolve("evil-agent"), outside);
    } catch (UnsupportedOperationException | IOException e) {
      Assumptions.abort("当前文件系统不支持符号链接：" + e.getMessage());
    }

    assertThatThrownBy(
            () ->
                service.instantiate(
                    Principal.ANONYMOUS,
                    "general-assistant",
                    new PersonaInstantiateRequest(
                        "evil-agent",
                        new PersonaProviderSelection("mock", "mock-model"),
                        null,
                        null,
                        false)))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.SYMLINK_ESCAPE);
    assertThat(Files.readString(outsideDefinition)).isEqualTo("sentinel");
  }

  @Test
  @DisplayName("从完整 Markdown 创建与更新要求路径 id 一致")
  void markdownCrudChecksPathId() {
    PersonaService service = localService(true);

    Persona created =
        service.createFromMarkdown(
            Principal.ANONYMOUS,
            "markdown-persona",
            PersonaTestFixtures.markdown("markdown-persona"));
    assertThat(created.id()).isEqualTo("markdown-persona");

    Persona updated =
        service.updateFromMarkdown(
            Principal.ANONYMOUS,
            "markdown-persona",
            PersonaTestFixtures.markdown(
                "markdown-persona", "Markdown v2", "team", "更新摘要", "# Markdown 正文"));
    assertThat(updated.name()).isEqualTo("Markdown v2");

    assertThatThrownBy(
            () ->
                service.updateFromMarkdown(
                    Principal.ANONYMOUS,
                    "markdown-persona",
                    PersonaTestFixtures.markdown("different-id")))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.INVALID_PERSONA_DEFINITION);
  }

  @Test
  @DisplayName("坏自定义文件以诊断隔离，内置预设仍完整")
  void malformedCustomFileDoesNotBreakList() throws IOException {
    PersonaService service = localService(true);
    Path broken = root.resolve("personas").resolve("broken-persona");
    Files.createDirectories(broken);
    Files.writeString(broken.resolve("PERSONA.md"), "---\nid: [broken\n---\n\n正文");

    PersonaListing listing = service.list(Principal.ANONYMOUS, PersonaQuery.all());

    assertThat(listing.items()).hasSize(12);
    assertThat(listing.diagnostics())
        .singleElement()
        .extracting(PersonaDiagnostic::id)
        .isEqualTo("broken-persona");
  }

  @Test
  @DisplayName("未知人格返回 404 语义异常")
  void unknownPersonaIsNotFound() {
    PersonaService service = localService(true);

    assertThatThrownBy(() -> service.get(Principal.ANONYMOUS, "ghost-persona"))
        .isInstanceOf(PersonaException.class)
        .extracting(error -> ((PersonaException) error).code())
        .isEqualTo(PersonaErrorCode.PERSONA_NOT_FOUND);
  }

  private PersonaService localService(boolean writesEnabled) {
    return service(new PersonaInstantiator(Set.of("read_file")), writesEnabled);
  }

  private PersonaService service(PersonaInstantiator instantiator, boolean writesEnabled) {
    PersonaStore store =
        new PersonaStore(
            new PersonaBoundaryValidator(
                root.resolve("personas"), PersonaMarkdownCodec.DEFAULT_MAX_FILE_BYTES));
    return PersonaService.create(
        new PersonaPresetCatalog(),
        store,
        instantiator,
        agentLoader(),
        new AgentStore(root),
        null,
        null,
        writesEnabled);
  }

  private PersonaService authenticatedService(boolean writesEnabled) {
    PersonaStore store =
        new PersonaStore(
            new PersonaBoundaryValidator(
                root.resolve("personas"), PersonaMarkdownCodec.DEFAULT_MAX_FILE_BYTES));
    return PersonaService.create(
        new PersonaPresetCatalog(),
        store,
        new PersonaInstantiator(Set.of("read_file")),
        agentLoader(),
        new AgentStore(root),
        null,
        new DefaultAccessAuthorizer(false),
        writesEnabled);
  }

  private AgentLoader agentLoader() {
    return new AgentLoader(root.resolve("agents"), Set.of("mock"), Set.of("read_file"));
  }
}
