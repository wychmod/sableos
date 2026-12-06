package com.sableos.web.api.dto;

import com.sableos.core.hook.HookActionType;
import com.sableos.core.hook.HookPoint;
import com.sableos.core.hook.HookScope;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 更新生命周期 Hook 规则请求（029）：与 {@link CreateHookRuleRequest} 同形，全量覆盖可编辑字段。 */
public record UpdateHookRuleRequest(
    String name,
    String description,
    HookPoint hookPoint,
    Integer priority,
    Boolean enabled,
    HookScope scope,
    List<String> allowedInputFields,
    HookActionType actionType,
    Map<String, Object> actionConfig,
    Boolean allowExternalSideEffect,
    Integer timeoutMs) {

  public UpdateHookRuleRequest {
    scope = scope == null ? null : new HookScope(scope.profileNames(), scope.toolNames());
    allowedInputFields =
        allowedInputFields == null
            ? null
            : Collections.unmodifiableList(new ArrayList<>(allowedInputFields));
    actionConfig =
        actionConfig == null
            ? null
            : Collections.unmodifiableMap(new LinkedHashMap<>(actionConfig));
  }
}
