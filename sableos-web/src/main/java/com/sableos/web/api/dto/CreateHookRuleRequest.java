package com.sableos.web.api.dto;

import com.sableos.core.hook.HookActionType;
import com.sableos.core.hook.HookPoint;
import com.sableos.core.hook.HookScope;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 创建生命周期 Hook 规则请求（029，契约 {@code contracts/hooks-admin-api.md} §2.2）。
 *
 * <p>省略字段由服务端补默认值：{@code priority=100}、{@code enabled=true}、 {@code
 * allowExternalSideEffect=false}、{@code timeoutMs} 取节点默认超时。
 */
public record CreateHookRuleRequest(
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

  public CreateHookRuleRequest {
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
