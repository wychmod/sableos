import { API_BASE_V2, request } from './client'
import { readEventStream } from './sse'
import type {
  AgentDetailView,
  AgentDiagnosticsReport,
  AgentView,
  CreateSessionPayload,
  GeneratedFilesView,
  HealthView,
  InteractionRespondPayload,
  InteractionRespondView,
  MemoryView,
  ProfileView,
  PreflightAcceptedView,
  PreflightReportView,
  ReplyView,
  RunInteractionView,
  ScheduleExecution,
  ScheduleView,
  SessionSummary,
  SessionView,
  SystemInfo,
  ToolView,
  RunEvent,
  WaitingRunView,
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
