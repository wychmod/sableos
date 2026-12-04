export interface RunEvent {
  eventId: string
  runId: string
  sessionId: string
  traceId: string | null
  seq: number
  type: string
  timestamp: string
  payload: Record<string, unknown>
}

export interface RunStatusView {
  runId: string
  sessionId: string
  status: string
  terminal: boolean
  terminalReason: string | null
  errorMessage: string | null
  partialOutputIncomplete: boolean
  waitingRequestId?: string | null
  activeElapsedMs?: number
}

export interface ApiEnvelope<T> {
  code: number
  message: string
  data: T
  timestamp: string
  traceId: string | null
}

export type MessageRole = 'USER' | 'ASSISTANT' | 'TOOL'

export interface SessionMessage {
  role: MessageRole
  content: string | null
  toolName: string | null
  success: boolean | null
}

export interface SessionView {
  id: string
  profileName: string
  channel: string
  userId: string
  status: 'active' | 'archived'
  createdAt: string
  lastActiveAt: string
  messages: SessionMessage[]
}

export interface SessionSummary {
  id: string
  profileName: string
  channel: string
  userId: string
  status: 'active' | 'archived'
  createdAt: string
  lastActiveAt: string
  messageCount: number
}

export interface CreateSessionPayload {
  profile: string
  userId?: string
}

export interface ReplyView {
  reply: string
}

export interface ProfileView {
  name: string
  description: string | null
  provider: string | null
  model: string | null
  tools: string[]
  channels: string[]
}

export interface ProviderStatus {
  name: string
  type: string
  reachable: boolean
  latencyMs: number | null
  error: string | null
}

export interface SystemInfo {
  app: string
  version: string
  providers: ProviderStatus[]
}

export interface HealthView {
  status: string
}

export interface ToolView {
  name: string
  description: string | null
  inputSchema: string
}

export interface MemoryView {
  profile: string
  content: string
}

export type ScheduleLastStatus = 'success' | 'failed' | null

export interface ScheduleView {
  scheduleId: number
  profileName: string
  scheduleKey: string
  displayName: string
  cron: string
  zone: string
  message: string
  enabled: boolean
  retired: boolean
  nextRunAt: string | null
  lastRunAt: string | null
  lastStatus: ScheduleLastStatus
  runCount: number
  updatedAt: string
}

export interface ScheduleExecution {
  id: number
  scheduleId: number | null
  sessionId: string
  startedAt: string
  success: boolean
  errorMessage: string | null
  durationMs: number
}

// ---------------------------------------------------------------- 第 30 节：Agent 管理与工作区

export interface ScheduleConfigView {
  id: string | null
  cron: string | null
  zone: string | null
  message: string | null
}

export interface AgentView {
  name: string
  description: string | null
  provider: string | null
  model: string | null
  tools: string[]
  channels: string[]
  schedules: ScheduleConfigView[]
}

export interface FileNode {
  name: string
  path: string
  directory: boolean
  children: FileNode[]
}

export interface AgentDetailView {
  agent: AgentView
  files: FileNode[]
}

export interface GeneratedFilesView {
  files: Record<string, string>
}

// ---------------------------------------------------------------- 022：运行交互请求

export type InteractionType = 'QUESTION' | 'APPROVAL'

export type InteractionStatus =
  | 'PENDING'
  | 'ANSWERED'
  | 'APPROVED'
  | 'DENIED'
  | 'EXPIRED'
  | 'CANCELLED'

/** 022：等待人工答复 / 审批的请求。字段对齐 web-interaction-api §3.1。 */
export interface RunInteractionView {
  requestId: string
  runId: string
  sessionId: string
  interactionType: InteractionType
  status: InteractionStatus
  initiatorPrincipalId: string | null
  toolCallId: string | null
  toolName: string | null
  logicalTarget: string | null
  resolvedTarget: string | null
  targetVersion: string | null
  paramsHash: string | null
  paramsSummary: string | null
  question: InteractionQuestionPayload | null
  decidedByPrincipalId: string | null
  decisionNote: string | null
  decidedAt: string | null
  executionPhase: string | null
  executionOutcome: string | null
  executionToolInvocationId: number | null
  invalidationReason: string | null
  expiresAt: string | null
  createdAt: string
}

/** QUESTION 的题目结构。 */
export interface InteractionQuestionPayload {
  prompt?: string
  options?: string[]
  allowNote?: boolean
  noteLabel?: string
}

export interface InteractionRespondPayload {
  decision: 'ANSWER' | 'APPROVE' | 'DENY'
  selectedOption?: string
  answerText?: string
  note?: string
}

export interface InteractionRespondView {
  requestId: string
  runId: string
  status: InteractionStatus
  idempotentReplay: boolean
  runStatus: string | null
  resumeScheduled: boolean
  decidedByPrincipalId: string | null
  decidedAt: string | null
}

/** GET /sessions/{id}/waiting：刷新后重建等待卡片的线索。 */
export interface WaitingRunView {
  runId: string
  requestId: string
}
