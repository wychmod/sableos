package com.sableos.tool.notify;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.sableos.core.hook.HookNotifyDispatcher;
import com.sableos.core.notify.NotifyChannelStore;
import com.sableos.core.notify.NotifyChannelView;
import com.sableos.tool.sandbox.ActionType;
import com.sableos.tool.sandbox.Sandbox;
import com.sableos.tool.sandbox.SandboxAction;
import com.sableos.tool.sandbox.SandboxViolationException;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

/** 029：Hook 外发严格「先沙箱、后发送」，拒绝时零网络请求。 */
class SandboxCheckedHookNotifyDispatcherTest {

  private static final String CHANNEL = "ops-alerts";
  private static final String URL = "https://hooks.example.com/ops";
  private static final String MESSAGE = "event=evt_1 hook=run-end status=FAILED";
  private static final Instant NOW = Instant.parse("2026-12-03T04:00:00Z");

  private NotifyChannelStore channelStore;
  private NotifyChannelAdapter adapter;
  private Sandbox sandbox;
  private SandboxCheckedHookNotifyDispatcher dispatcher;

  @BeforeEach
  void setUp() {
    channelStore = mock(NotifyChannelStore.class);
    adapter = mock(NotifyChannelAdapter.class);
    sandbox = mock(Sandbox.class);
    dispatcher = new SandboxCheckedHookNotifyDispatcher(channelStore, adapter, sandbox);
  }

  @Test
  @DisplayName("先 Sandbox.enforce 再 adapter.send，目标带渠道 url")
  void enforcesSandboxBeforeSending() {
    when(channelStore.find(CHANNEL)).thenReturn(Optional.of(channel()));

    dispatcher.dispatch(CHANNEL, MESSAGE);

    InOrder order = inOrder(sandbox, adapter);
    order.verify(sandbox).enforce(new SandboxAction(ActionType.HTTP_REQUEST, URL));
    ArgumentCaptor<NotifyTarget> target = ArgumentCaptor.forClass(NotifyTarget.class);
    order.verify(adapter).send(target.capture(), eq(MESSAGE));
    assertEquals("webhook", target.getValue().channelType());
    assertEquals(URL, target.getValue().config().get("url"));
    assertEquals("tag", target.getValue().config().get("label"));
  }

  @Test
  @DisplayName("沙箱拒绝抛 HookSandboxViolationException 且 adapter 零调用")
  void sandboxDenialNeverSends() {
    when(channelStore.find(CHANNEL)).thenReturn(Optional.of(channel()));
    doThrow(new SandboxViolationException("not allowed"))
        .when(sandbox)
        .enforce(any(SandboxAction.class));

    HookNotifyDispatcher.HookSandboxViolationException failure =
        assertThrows(
            HookNotifyDispatcher.HookSandboxViolationException.class,
            () -> dispatcher.dispatch(CHANNEL, MESSAGE));

    assertTrue(failure.getCause() instanceof SandboxViolationException);
    verifyNoInteractions(adapter);
  }

  @Test
  @DisplayName("渠道不存在抛 IllegalArgumentException 且零沙箱/零发送")
  void missingChannelFailsBeforeSandbox() {
    when(channelStore.find("missing")).thenReturn(Optional.empty());

    assertThrows(IllegalArgumentException.class, () -> dispatcher.dispatch("missing", MESSAGE));

    verifyNoInteractions(sandbox, adapter);
  }

  @Test
  @DisplayName("适配器缺失在沙箱放行后失败，零发送")
  void missingAdapterFailsAfterSandbox() {
    when(channelStore.find(CHANNEL)).thenReturn(Optional.of(channel()));
    SandboxCheckedHookNotifyDispatcher withoutAdapter =
        new SandboxCheckedHookNotifyDispatcher(channelStore, null, sandbox);

    assertThrows(IllegalStateException.class, () -> withoutAdapter.dispatch(CHANNEL, MESSAGE));

    verify(sandbox).enforce(new SandboxAction(ActionType.HTTP_REQUEST, URL));
  }

  @Test
  @DisplayName("发送失败向上抛出，交由 Hook 引擎映射 FAILED")
  void sendFailurePropagates() {
    when(channelStore.find(CHANNEL)).thenReturn(Optional.of(channel()));
    doThrow(new IllegalStateException("upstream 500"))
        .when(adapter)
        .send(any(NotifyTarget.class), anyString());

    assertThrows(IllegalStateException.class, () -> dispatcher.dispatch(CHANNEL, MESSAGE));

    verify(sandbox).enforce(new SandboxAction(ActionType.HTTP_REQUEST, URL));
  }

  private static NotifyChannelView channel() {
    return new NotifyChannelView(CHANNEL, "webhook", URL, "运维告警", Map.of("label", "tag"), NOW, NOW);
  }
}
