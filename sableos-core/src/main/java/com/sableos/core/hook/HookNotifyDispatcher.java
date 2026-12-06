package com.sableos.core.hook;

/**
 * 外发通知依赖倒置契约：core 不依赖 {@code sableos-tool} 的 Sandbox 与 NotifyChannelAdapter。
 *
 * <p>{@code sableos-tool} 的实现必须严格按顺序执行：
 *
 * <ol>
 *   <li>现查 {@code NotifyChannelStore.find(channelName)}；不存在抛 {@link IllegalArgumentException}；
 *   <li>先调用 {@code WhitelistSandbox.enforce(new SandboxAction(ActionType.HTTP_REQUEST, url))}；
 *   <li>通过后再调用 {@code NotifyChannelAdapter.send(target, sanitizedMessage)}。
 * </ol>
 */
public interface HookNotifyDispatcher {

  void dispatch(String channelName, String sanitizedMessage);

  /** core 侧沙箱拒绝语义异常，供 {@link NotifyChannelHookHandler} 精准映射为 SANDBOX_DENIED。 */
  final class HookSandboxViolationException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public HookSandboxViolationException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}
