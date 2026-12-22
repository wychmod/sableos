package com.sableos.persona;

import com.sableos.core.agent.AgentBoundaryException;
import com.sableos.core.agent.AgentLifecycleService;
import com.sableos.core.agent.AgentLoader;
import com.sableos.core.agent.AgentStore;
import com.sableos.core.security.AccessAuthorizer;
import com.sableos.core.security.Principal;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;

/** 人格库统一门面：查询、CRUD、内置只读保护与 copy-in 实例化。 */
public final class PersonaService {

  private static final Comparator<Persona> RESULT_ORDER =
      Comparator.comparing(Persona::source)
          .thenComparing(persona -> persona.category().toLowerCase(Locale.ROOT))
          .thenComparing(Persona::id);

  private final PersonaPresetCatalog catalog;
  private final PersonaStore store;
  private final PersonaInstantiator instantiator;
  private final AgentLoader agentLoader;
  private final AgentStore agentStore;
  private final AgentLifecycleService lifecycleService;
  private final AccessAuthorizer authorizer;
  private final boolean customWriteEnabled;
  private final PersonaMarkdownCodec codec = new PersonaMarkdownCodec();
  private final ConcurrentMap<String, ReentrantLock> agentLocks = new ConcurrentHashMap<>();

  private PersonaService(
      PersonaPresetCatalog catalog,
      PersonaStore store,
      PersonaInstantiator instantiator,
      AgentLoader agentLoader,
      AgentStore agentStore,
      AgentLifecycleService lifecycleService,
      AccessAuthorizer authorizer,
      boolean customWriteEnabled) {
    this.catalog = catalog;
    this.store = store;
    this.instantiator = instantiator;
    this.agentLoader = agentLoader;
    this.agentStore = agentStore;
    this.lifecycleService = lifecycleService;
    this.authorizer = authorizer;
    this.customWriteEnabled = customWriteEnabled;
  }

  /** Spring / REST 装配：读写都接 018 鉴权。 */
  public static PersonaService create(
      PersonaPresetCatalog catalog,
      PersonaStore store,
      PersonaInstantiator instantiator,
      AgentLoader agentLoader,
      AgentStore agentStore,
      AgentLifecycleService lifecycleService,
      AccessAuthorizer authorizer,
      boolean customWriteEnabled) {
    return new PersonaService(
        catalog,
        store,
        instantiator,
        agentLoader,
        agentStore,
        lifecycleService,
        authorizer,
        customWriteEnabled);
  }

  /** 轻命令装配：进程内无 Spring 主体，鉴权由本地文件系统权限兜底。 */
  public static PersonaService local(
      PersonaPresetCatalog catalog,
      PersonaStore store,
      PersonaInstantiator instantiator,
      AgentLoader agentLoader,
      AgentStore agentStore) {
    return new PersonaService(
        catalog, store, instantiator, agentLoader, agentStore, null, null, true);
  }

  /** 合并内置与自定义人格，按 source → category → id 稳定排序。 */
  public PersonaListing list(Principal principal, PersonaQuery query) {
    requireRead(principal);
    PersonaQuery effective = query == null ? PersonaQuery.all() : query;
    PersonaListing custom = store.list();
    List<PersonaDiagnostic> diagnostics = new ArrayList<>(custom.diagnostics());
    Map<String, Persona> merged = new LinkedHashMap<>();
    for (Persona preset : catalog.all()) {
      merged.put(preset.id(), preset);
    }
    for (Persona persona : custom.items()) {
      if (catalog.find(persona.id()).isPresent()) {
        diagnostics.add(
            new PersonaDiagnostic(
                persona.id(), PersonaErrorCode.PERSONA_ID_CONFLICT.name(), "自定义人格与内置预设同名，已隔离"));
        continue;
      }
      merged.put(persona.id(), persona);
    }
    List<Persona> filtered =
        merged.values().stream()
            .filter(persona -> matches(persona, effective))
            .sorted(RESULT_ORDER)
            .toList();
    return new PersonaListing(filtered, diagnostics);
  }

  /** 读取单个人格；内置优先。 */
  public Persona get(Principal principal, String id) {
    requireRead(principal);
    PersonaMarkdownCodec.requireValidId(id);
    Optional<Persona> preset = catalog.find(id);
    if (preset.isPresent()) {
      return preset.get();
    }
    return store
        .find(id)
        .orElseThrow(() -> new PersonaException(PersonaErrorCode.PERSONA_NOT_FOUND, "人格不存在：" + id));
  }

  /** 创建自定义人格。 */
  public Persona create(Principal principal, PersonaDraft draft) {
    requireCustomWrite(principal);
    if (draft == null) {
      throw new PersonaException(PersonaErrorCode.INVALID_PERSONA_DEFINITION, "人格定义不能为空");
    }
    PersonaMarkdownCodec.requireValidId(draft.id());
    if (catalog.conflictsIgnoreCase(draft.id())) {
      throw new PersonaException(
          PersonaErrorCode.PERSONA_ID_CONFLICT, "人格 id 与内置预设冲突：" + draft.id());
    }
    return store.create(draft);
  }

  /** 从完整 PERSONA.md 导入；CLI 与 REST raw 内容共用。 */
  public Persona createFromMarkdown(Principal principal, String expectedId, String markdown) {
    requireCustomWrite(principal);
    int bytes = markdown == null ? 0 : markdown.getBytes(StandardCharsets.UTF_8).length;
    if (bytes > store.maxFileBytes()) {
      throw new PersonaException(
          PersonaErrorCode.CONTENT_TOO_LARGE,
          "人格文件超过上限：actual=" + bytes + ", max=" + store.maxFileBytes());
    }
    PersonaDraft draft = codec.parseDraft(markdown);
    if (expectedId != null && !expectedId.equals(draft.id())) {
      throw new PersonaException(
          PersonaErrorCode.INVALID_PERSONA_DEFINITION, "路径 id 与 frontmatter.id 不一致");
    }
    return create(principal, draft);
  }

  /** 更新自定义人格；内置预设一律拒绝。 */
  public Persona update(Principal principal, String id, PersonaDraft draft) {
    requireCustomWrite(principal);
    requireNotBuiltin(id);
    return store.update(id, draft);
  }

  /** 从完整 PERSONA.md 更新自定义人格。 */
  public Persona updateFromMarkdown(Principal principal, String id, String markdown) {
    requireCustomWrite(principal);
    requireNotBuiltin(id);
    int bytes = markdown == null ? 0 : markdown.getBytes(StandardCharsets.UTF_8).length;
    if (bytes > store.maxFileBytes()) {
      throw new PersonaException(
          PersonaErrorCode.CONTENT_TOO_LARGE,
          "人格文件超过上限：actual=" + bytes + ", max=" + store.maxFileBytes());
    }
    PersonaDraft draft = codec.parseDraft(markdown);
    if (!id.equals(draft.id())) {
      throw new PersonaException(
          PersonaErrorCode.INVALID_PERSONA_DEFINITION, "路径 id 与 frontmatter.id 不一致");
    }
    return store.update(id, draft);
  }

  /** 删除自定义人格；内置预设一律拒绝。 */
  public void delete(Principal principal, String id) {
    requireCustomWrite(principal);
    requireNotBuiltin(id);
    store.delete(id);
  }

  /** 控制器在解析查询参数 / 请求体前先执行读取鉴权。 */
  public void checkReadAccess(Principal principal) {
    requireRead(principal);
  }

  /** 控制器在解析请求体前先执行写入鉴权。 */
  public void checkWriteAccess(Principal principal) {
    requireWrite(principal);
  }

  /** copy-in 生成独立 Agent；预览零写盘。 */
  public PersonaInstantiation instantiate(
      Principal principal, String personaId, PersonaInstantiateRequest request) {
    requireWrite(principal);
    Persona persona = getForInstantiation(personaId);
    PersonaInstantiation preview = instantiator.build(persona, request, agentLoader);
    if (preview.previewOnly()) {
      return preview;
    }
    String agentName = preview.agentName();
    ReentrantLock lock = agentLocks.computeIfAbsent(agentName, ignored -> new ReentrantLock());
    lock.lock();
    try {
      try {
        if (agentAlreadyExists(agentName)) {
          throw new PersonaException(
              PersonaErrorCode.AGENT_ALREADY_EXISTS, "Agent 已存在：" + agentName);
        }
        Path agentDir;
        try {
          agentDir =
              agentStore.writeAll(
                  agentName,
                  Map.of(
                      com.sableos.core.agent.AgentDefinitionFile.FILE_NAME,
                      preview.agentMarkdown()));
        } catch (AgentBoundaryException e) {
          throw boundaryFailure(e);
        } catch (RuntimeException e) {
          throw new PersonaException(PersonaErrorCode.PERSONA_IO_ERROR, "写入 Agent 目录失败", e);
        }
        try {
          if (lifecycleService == null) {
            agentLoader.deriveProfile(agentDir);
          } else {
            lifecycleService.register(agentDir);
          }
        } catch (IOException | RuntimeException e) {
          agentStore.delete(agentDir);
          throw new PersonaException(
              PersonaErrorCode.INVALID_PERSONA_DEFINITION, "Agent 登记失败：" + safe(e.getMessage()), e);
        }
        return new PersonaInstantiation(
            preview.personaId(),
            preview.source(),
            preview.agentName(),
            preview.agentMarkdown(),
            preview.warnings(),
            false,
            true);
      } catch (AgentBoundaryException e) {
        throw boundaryFailure(e);
      }
    } finally {
      lock.unlock();
    }
  }

  private Persona getForInstantiation(String personaId) {
    PersonaMarkdownCodec.requireValidId(personaId);
    Optional<Persona> preset = catalog.find(personaId);
    if (preset.isPresent()) {
      return preset.get();
    }
    return store
        .find(personaId)
        .orElseThrow(
            () -> new PersonaException(PersonaErrorCode.PERSONA_NOT_FOUND, "人格不存在：" + personaId));
  }

  private boolean agentAlreadyExists(String agentName) {
    try {
      if (agentStore.exists(agentName)) {
        return true;
      }
    } catch (AgentBoundaryException e) {
      throw boundaryFailure(e);
    }
    return lifecycleService != null && lifecycleService.get(agentName).isPresent();
  }

  private static PersonaException boundaryFailure(AgentBoundaryException error) {
    PersonaErrorCode code =
        error.symlink() ? PersonaErrorCode.SYMLINK_ESCAPE : PersonaErrorCode.PATH_OUTSIDE_BOUNDARY;
    return new PersonaException(code, safe(error.getMessage()), error);
  }

  private static boolean matches(Persona persona, PersonaQuery query) {
    if (query.source() != null && persona.source() != query.source()) {
      return false;
    }
    if (query.category() != null
        && !PersonaText.equalsIgnoreCase(query.category(), persona.category())) {
      return false;
    }
    if (query.keyword() == null) {
      return true;
    }
    String keyword = query.keyword();
    if (PersonaText.containsIgnoreCase(persona.id(), keyword)
        || PersonaText.containsIgnoreCase(persona.name(), keyword)
        || PersonaText.containsIgnoreCase(persona.summary(), keyword)) {
      return true;
    }
    for (String tag : persona.tags()) {
      if (PersonaText.containsIgnoreCase(tag, keyword)) {
        return true;
      }
    }
    return false;
  }

  private void requireNotBuiltin(String id) {
    PersonaMarkdownCodec.requireValidId(id);
    if (catalog.find(id).isPresent()) {
      throw new PersonaException(PersonaErrorCode.BUILTIN_READONLY, "内置人格预设只读，不允许修改或删除：" + id);
    }
  }

  private void requireCustomWrite(Principal principal) {
    requireWrite(principal);
    if (!customWriteEnabled) {
      throw new PersonaException(PersonaErrorCode.CUSTOM_WRITE_DISABLED, "自定义人格写入已禁用");
    }
  }

  private void requireRead(Principal principal) {
    if (authorizer != null) {
      authorizer.requireAuthenticated(principal);
    }
  }

  private void requireWrite(Principal principal) {
    if (authorizer != null) {
      authorizer.requireAdmin(principal);
    }
  }

  private static String safe(String value) {
    return value == null ? null : value.replaceAll("[\r\n]", "_");
  }
}
