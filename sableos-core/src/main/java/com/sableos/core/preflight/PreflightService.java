package com.sableos.core.preflight;

import com.sableos.core.run.RunRecord;
import com.sableos.core.security.Principal;

/** 试跑入口与报告查询（{@code contracts/preflight-core.md} §1）。 */
public interface PreflightService {

  /**
   * 受理一次试跑。
   *
   * @param principal 可信主体
   * @param profileName 已登记的 Agent 名
   * @param message 试跑指令（非空）
   * @return 立即返回的 018 运行记录（状态 {@code ACCEPTED}）
   */
  RunRecord start(Principal principal, String profileName, String message);

  /**
   * 查询试跑报告。
   *
   * @param principal 可信主体
   * @param profileName 目标 Agent 名
   * @param runId 试跑运行标识
   * @return 部分或完成的报告
   */
  PreflightReport get(Principal principal, String profileName, String runId);
}
