import { API_BASE_V2, request } from './client'
import { readEventStream } from './sse'
import type {
  AgentDetailView,
  AgentDiagnosticsReport,
  AgentView,
  ApproveCandidatePayload,
  AuditQueryOptions,
  CreateMemoryEntryPayload,
  CreateSessionPayload,
  GeneratedFilesView,
  HealthView,
  InteractionRespondPayload,
  InteractionRespondView,
  MemoryCandidateView,
  MemoryEntryView,
  MemoryView,
  NotifyChannelPayload,
  NotifyChannelView,
  ProfileView,
  PreflightAcceptedView,
  PreflightReportView,
  ReplyView,
  RunInteractionView,
  ScheduleExecution,
  ScheduleView,
  SessionAuditView,
  SessionPageView,
  SessionSearchQuery,
  SessionSummary,
  SessionTodoView,
  SessionView,
  SystemInfo,
  ToolView,
  TraceAuditView,
  RunEvent,
  WaitingRunView,
  WhitelistCreatePayload,
  WhitelistEntryView,
  WhitelistType,
  WhitelistUpdatePayload,
} from '../types/api'

/** 022：流式运行的可选交互参数。 */
export interface StreamRunOptions {
  interactive?: boolean
  waitTimeoutSeconds?: number
}

function runStreamBody(content: string, options: StreamRunOptions): Record<string, unknown> {
  const body: Record<string, unknown> = { content }
  if (options.interactive !== undefined) {
    body.interactive = options.interactive
  }
  if (options.waitTimeoutSeconds !== undefined) {
    body.waitTimeoutSeconds = options.waitTimeoutSeconds
  }
  return body
}

const sessionPath = (id: string) => `/sessions/${encodeURIComponent(id)}`

export function createSession(payload: CreateSessionPayload): Promise<SessionView> {
  return request<SessionView>('/sessions', {
    method: 'POST',
    body: payload,
    timeoutMs: 15_000,
  })
}

export function sendSessionMessage(id: string, content: string): Promise<ReplyView> {
  return request<ReplyView>(`${sessionPath(id)}/messages`, {
    method: 'POST',
    body: { content },
    timeoutMs: 90_000,
  })
}

export function streamSessionRun(
  id: string,
  content: string,
  onEvent: (event: RunEvent) => void,
  signal?: AbortSignal,
  options: StreamRunOptions = {},
): Promise<void> {
  return readEventStream(
    `${sessionPath(id)}/runs/stream`,
    { method: 'POST', body: runStreamBody(content, options), signal },
    { onEvent },
  )
}

export function streamAgentSessionRun(
  name: string,
  content: string,
  onEvent: (event: RunEvent) => void,
  signal?: AbortSignal,
  options: StreamRunOptions = {},
): Promise<void> {
  return readEventStream(
    `${agentPath(name)}/session/runs/stream`,
    { method: 'POST', body: runStreamBody(content, options), signal },
    { onEvent },
  )
}

export function cancelRun(runId: string): Promise<{ status: string }> {
  return request(`${runPath(runId)}/cancel`, { method: 'POST', timeoutMs: 15_000 })
}

export function getRunStatus(runId: string): Promise<import('../types/api').RunStatusView> {
  return request(`${runPath(runId)}`, { timeoutMs: 15_000 })
}

const runPath = (runId: string) => `/runs/${encodeURIComponent(runId)}`

/** 022：列出一个运行的全部等待请求（含已决定的历史）。 */
export function listRunInteractions(runId: string): Promise<RunInteractionView[]> {
  return request<RunInteractionView[]>(`${runPath(runId)}/interactions`, { timeoutMs: 15_000 })
}

/** 022：提交答复 / 批准 / 拒绝。409 表示已过期、已取消或已被他人决定。 */
export function respondInteraction(
  requestId: string,
  payload: InteractionRespondPayload,
): Promise<InteractionRespondView> {
  return request<InteractionRespondView>(
    `/interactions/${encodeURIComponent(requestId)}/respond`,
    { method: 'POST', body: payload, timeoutMs: 15_000 },
  )
}

/** 022：会话当前是否有等待交互的运行；没有时返回 null。 */
export function getWaitingRun(sessionId: string): Promise<WaitingRunView | null> {
  return request<WaitingRunView | null>(`${sessionPath(sessionId)}/waiting`, { timeoutMs: 15_000 })
}

export function getSession(id: string): Promise<SessionView> {
  return request<SessionView>(sessionPath(id), {
    timeoutMs: 15_000,
  })
}

export function listSessions(status?: 'active' | 'archived'): Promise<SessionSummary[]> {
  const query = status ? `?status=${encodeURIComponent(status)}` : ''
  return request<SessionSummary[]>(`/sessions${query}`, {
    timeoutMs: 15_000,
  })
}

export function archiveSession(id: string): Promise<null> {
  return request<null>(sessionPath(id), {
    method: 'DELETE',
    timeoutMs: 15_000,
  })
}

/**
 * 024 / 036：读取会话当前任务清单（只读）。
 *
 * <p>清单的唯一写入入口仍是 {@code todo_write} 工具，本接口不提供写能力。归档会话在有权时
 * 仍可回看——后端按 018 的会话访问边界判权（401 / 403 / 404），前端不得提前拦截。
 */
export function getSessionTodos(sessionId: string): Promise<SessionTodoView> {
  return request<SessionTodoView>(`${sessionPath(sessionId)}/todos`, { timeoutMs: 15_000 })
}

export function invokeAgent(name: string, message: string): Promise<ReplyView> {
  return request<ReplyView>(`/agents/${encodeURIComponent(name)}/invoke`, {
    method: 'POST',
    body: { message },
    timeoutMs: 90_000,
  })
}

/** 030：发起一次试跑，返回 202 受理结果。 */
export function startPreflight(name: string, message: string): Promise<PreflightAcceptedView> {
  return request<PreflightAcceptedView>(`/agents/${encodeURIComponent(name)}/preflights`, {
    method: 'POST',
    body: { message },
    timeoutMs: 15_000,
  })
}

/** 030：按 runId 轮询试跑报告（含终态）。 */
export function getPreflightReport(name: string, runId: string): Promise<PreflightReportView> {
  return request<PreflightReportView>(
    `/agents/${encodeURIComponent(name)}/preflights/${encodeURIComponent(runId)}`,
    { timeoutMs: 15_000 },
  )
}

export function listProfiles(): Promise<ProfileView[]> {
  return request<ProfileView[]>('/profiles', {
    timeoutMs: 15_000,
  })
}

export function listTools(): Promise<ToolView[]> {
  return request<ToolView[]>('/tools', {
    timeoutMs: 15_000,
  })
}

export function getHealth(): Promise<HealthView> {
  return request<HealthView>('/health', {
    timeoutMs: 15_000,
  })
}

export function getInfo(): Promise<SystemInfo> {
  return request<SystemInfo>('/info', {
    timeoutMs: 20_000,
  })
}

const schedulePath = (id: number) => `/schedules/${id}`

export function listSchedules(): Promise<ScheduleView[]> {
  return request<ScheduleView[]>('/schedules', {
    base: API_BASE_V2,
    timeoutMs: 15_000,
  })
}

export function listScheduleExecutions(id: number): Promise<ScheduleExecution[]> {
  return request<ScheduleExecution[]>(`${schedulePath(id)}/executions`, {
    base: API_BASE_V2,
    timeoutMs: 15_000,
  })
}

export function runSchedule(id: number): Promise<ScheduleExecution> {
  return request<ScheduleExecution>(`${schedulePath(id)}/run`, {
    method: 'POST',
    base: API_BASE_V2,
    timeoutMs: 120_000,
  })
}

export function setScheduleEnabled(id: number, enabled: boolean): Promise<ScheduleView> {
  return request<ScheduleView>(schedulePath(id), {
    method: 'PUT',
    body: { enabled },
    base: API_BASE_V2,
    timeoutMs: 15_000,
  })
}

// ---------------------------------------------------------------- 第 30 节：Agent 管理与工作区

const agentPath = (name: string) => `/agents/${encodeURIComponent(name)}`

export function listAgents(): Promise<AgentView[]> {
  return request<AgentView[]>('/agents', { timeoutMs: 15_000 })
}

export function getAgent(name: string): Promise<AgentDetailView> {
  return request<AgentDetailView>(agentPath(name), { timeoutMs: 15_000 })
}

export function createAgent(name: string, description: string): Promise<AgentDetailView> {
  return request<AgentDetailView>('/agents', {
    method: 'POST',
    body: { name, description },
    timeoutMs: 30_000,
  })
}

export function updateAgent(name: string, content: string): Promise<AgentDetailView> {
  return request<AgentDetailView>(agentPath(name), {
    method: 'PUT',
    body: { content },
    timeoutMs: 30_000,
  })
}

export function deleteAgent(name: string): Promise<null> {
  return request<null>(agentPath(name), { method: 'DELETE', timeoutMs: 30_000 })
}

/** 一句话生成文件草稿（不落盘、不注册）；需要后端配置 sableos.author.model，未配置时 503。 */
export function generateAgentFiles(name: string, description: string): Promise<GeneratedFilesView> {
  return request<GeneratedFilesView>(`${agentPath(name)}/generate-files`, {
    method: 'POST',
    body: { description },
    timeoutMs: 120_000,
  })
}

export function saveAgentFiles(
  name: string,
  files: Record<string, string>,
): Promise<AgentDetailView> {
  return request<AgentDetailView>(`${agentPath(name)}/files`, {
    method: 'POST',
    body: { files },
    timeoutMs: 30_000,
  })
}

export function getAgentMemory(name: string): Promise<MemoryView> {
  return request<MemoryView>(`${agentPath(name)}/memory`, { timeoutMs: 15_000 })
}

/**
 * 031：读取单个 Agent 的配置与依赖诊断报告。
 *
 * <p>这是诊断页唯一的请求入口：只调用本 GET，不触达 /info、模型或 MCP 探测。
 */
export function getAgentDiagnostics(name: string): Promise<AgentDiagnosticsReport> {
  return request<AgentDiagnosticsReport>(`${agentPath(name)}/diagnostics`, { timeoutMs: 20_000 })
}

export function getAgentSession(name: string): Promise<SessionView> {
  return request<SessionView>(`${agentPath(name)}/session`, { timeoutMs: 15_000 })
}

export function sendAgentSessionMessage(name: string, content: string): Promise<ReplyView> {
  return request<ReplyView>(`${agentPath(name)}/session/messages`, {
    method: 'POST',
    body: { content },
    timeoutMs: 90_000,
  })
}

export function getWorkspaceFile(path: string): Promise<string> {
  return request<string>(`/workspace/file?path=${encodeURIComponent(path)}`, {
    timeoutMs: 15_000,
  })
}

export function writeWorkspaceFile(path: string, content: string): Promise<null> {
  return request<null>('/workspace/file', {
    method: 'POST',
    body: { path, content },
    timeoutMs: 30_000,
  })
}

// ---------------------------------------------------------------- 6.4：运维面（通知渠道 / 沙箱白名单 / 会话搜索 / 记忆条目）

const notifyChannelPath = (name: string) => `/notify-channels/${encodeURIComponent(name)}`

/** 列出全局通知渠道注册表。 */
export function listNotifyChannels(): Promise<NotifyChannelView[]> {
  return request<NotifyChannelView[]>('/notify-channels', { timeoutMs: 15_000 })
}

/** 新建通知渠道；重名返回 409。 */
export function createNotifyChannel(payload: NotifyChannelPayload): Promise<NotifyChannelView> {
  return request<NotifyChannelView>('/notify-channels', {
    method: 'POST',
    body: payload,
    timeoutMs: 15_000,
  })
}

/** 更新通知渠道；不存在返回 404。 */
export function updateNotifyChannel(
  name: string,
  payload: NotifyChannelPayload,
): Promise<NotifyChannelView> {
  return request<NotifyChannelView>(notifyChannelPath(name), {
    method: 'PUT',
    body: payload,
    timeoutMs: 15_000,
  })
}

/** 删除通知渠道；不存在返回 404。 */
export function deleteNotifyChannel(name: string): Promise<null> {
  return request<null>(notifyChannelPath(name), { method: 'DELETE', timeoutMs: 15_000 })
}

const whitelistPath = (id: number) => `/sandbox/whitelist/${id}`

/** 列出白名单条目；type 缺省表示全部。 */
export function listWhitelistEntries(type?: WhitelistType): Promise<WhitelistEntryView[]> {
  const query = type ? `?type=${encodeURIComponent(type)}` : ''
  return request<WhitelistEntryView[]>(`/sandbox/whitelist${query}`, { timeoutMs: 15_000 })
}

/** 单条白名单详情。 */
export function getWhitelistEntry(id: number): Promise<WhitelistEntryView> {
  return request<WhitelistEntryView>(whitelistPath(id), { timeoutMs: 15_000 })
}

/** 新增白名单条目；成功为 201，值非法 400，重复 409。 */
export function createWhitelistEntry(
  payload: WhitelistCreatePayload,
): Promise<WhitelistEntryView> {
  return request<WhitelistEntryView>('/sandbox/whitelist', {
    method: 'POST',
    body: payload,
    timeoutMs: 15_000,
  })
}

/** 修改白名单条目；type 不可变，只提交值与说明。 */
export function updateWhitelistEntry(
  id: number,
  payload: WhitelistUpdatePayload,
): Promise<WhitelistEntryView> {
  return request<WhitelistEntryView>(whitelistPath(id), {
    method: 'PUT',
    body: payload,
    timeoutMs: 15_000,
  })
}

/** 删除白名单条目。 */
export function deleteWhitelistEntry(id: number): Promise<null> {
  return request<null>(whitelistPath(id), { method: 'DELETE', timeoutMs: 15_000 })
}

/** 026：带筛选与 Keyset 游标的会话搜索；空筛选等价于「最近会话」。 */
export function searchSessions(query: SessionSearchQuery = {}): Promise<SessionPageView> {
  const params = new URLSearchParams()
  if (query.keyword?.trim()) params.set('keyword', query.keyword.trim())
  if (query.agent?.trim()) params.set('agent', query.agent.trim())
  if (query.status) params.set('status', query.status)
  if (query.cursor) params.set('cursor', query.cursor)
  if (query.limit !== undefined) params.set('limit', String(query.limit))
  const suffix = params.toString()
  return request<SessionPageView>(`/sessions/search${suffix ? `?${suffix}` : ''}`, {
    timeoutMs: 15_000,
  })
}

const memoryEntriesPath = (name: string) => `${agentPath(name)}/memory/entries`

/**
 * 027：列出目标 Agent 的结构化长期记忆条目。
 *
 * <p>{@code includeInvalidated} 缺省 false，只返回未作废条目；已认证且对该 Agent 有管理权是硬前提（401 / 403）。
 */
export function listMemoryEntries(
  name: string,
  includeInvalidated = false,
): Promise<MemoryEntryView[]> {
  const query = includeInvalidated ? '?includeInvalidated=true' : ''
  return request<MemoryEntryView[]>(`${memoryEntriesPath(name)}${query}`, { timeoutMs: 15_000 })
}

/**
 * 027：授权写入一条结构化长期记忆。
 *
 * <p>需要已认证且对该 Agent 有管理权；未携带令牌时后端按 401 拒绝。
 */
export function createMemoryEntry(
  name: string,
  payload: CreateMemoryEntryPayload,
): Promise<MemoryEntryView> {
  return request<MemoryEntryView>(memoryEntriesPath(name), {
    method: 'POST',
    body: payload,
    timeoutMs: 30_000,
  })
}

/** 027：授权作废一条结构化长期记忆；不存在 404、越权 403。 */
export function invalidateMemoryEntry(name: string, entryId: string): Promise<null> {
  return request<null>(`${memoryEntriesPath(name)}/${encodeURIComponent(entryId)}`, {
    method: 'DELETE',
    timeoutMs: 30_000,
  })
}

/** 027：列出记忆候选；status 缺省返回全部状态。 */
export function listMemoryCandidates(
  name: string,
  status?: string,
): Promise<MemoryCandidateView[]> {
  const query = status ? `?status=${encodeURIComponent(status)}` : ''
  return request<MemoryCandidateView[]>(`${agentPath(name)}/memory/candidates${query}`, {
    timeoutMs: 15_000,
  })
}

/** 027：批准候选，必须显式给出 scope。 */
export function approveMemoryCandidate(
  name: string,
  candidateId: string,
  payload: ApproveCandidatePayload,
): Promise<MemoryCandidateView> {
  return request<MemoryCandidateView>(
    `${agentPath(name)}/memory/candidates/${encodeURIComponent(candidateId)}/approve`,
    { method: 'POST', body: payload, timeoutMs: 60_000 },
  )
}

/** 027：拒绝候选，零后端写入。 */
export function rejectMemoryCandidate(
  name: string,
  candidateId: string,
  reason: string | null,
): Promise<MemoryCandidateView> {
  return request<MemoryCandidateView>(
    `${agentPath(name)}/memory/candidates/${encodeURIComponent(candidateId)}/reject`,
    { method: 'POST', body: { reason }, timeoutMs: 15_000 },
  )
}

/** 027：显式触发待对账候选的收敛。 */
export function reconcileMemoryCandidate(
  name: string,
  candidateId: string,
): Promise<MemoryCandidateView> {
  return request<MemoryCandidateView>(
    `${agentPath(name)}/memory/candidates/${encodeURIComponent(candidateId)}/reconcile`,
    { method: 'POST', timeoutMs: 60_000 },
  )
}

// ---------------------------------------------------------------- 6.4：审计查询（按会话 / 按 traceId）

/**
 * 两张表各带一套分页参数，只有显式传入的那套才进 query。
 *
 * <p>游标必须能被原样省略：`llmBefore` 为 null 表示「从最新一页开始」，若传成 0 会被后端按
 * 「必须为正整数」判 400。
 */
function auditQuery(options: AuditQueryOptions): string {
  const params = new URLSearchParams()
  if (options.llmLimit !== undefined) params.set('llmLimit', String(options.llmLimit))
  if (options.llmBefore !== undefined && options.llmBefore !== null) {
    params.set('llmBefore', String(options.llmBefore))
  }
  if (options.toolLimit !== undefined) params.set('toolLimit', String(options.toolLimit))
  if (options.toolBefore !== undefined && options.toolBefore !== null) {
    params.set('toolBefore', String(options.toolBefore))
  }
  const suffix = params.toString()
  return suffix ? `?${suffix}` : ''
}

/** 按会话查询一页模型审计与工具审计，附 Token 用量汇总；未认证 401、越权 403、不存在 404。 */
export function listSessionAudit(
  sessionId: string,
  options: AuditQueryOptions = {},
): Promise<SessionAuditView> {
  return request<SessionAuditView>(`${sessionPath(sessionId)}/audit${auditQuery(options)}`, {
    timeoutMs: 15_000,
  })
}

/** 按 traceId 查询一页模型审计与工具审计；结果已按主体可见性过滤。 */
export function listTraceAudit(
  traceId: string,
  options: AuditQueryOptions = {},
): Promise<TraceAuditView> {
  return request<TraceAuditView>(
    `/audit/traces/${encodeURIComponent(traceId)}${auditQuery(options)}`,
    { timeoutMs: 15_000 },
  )
}
