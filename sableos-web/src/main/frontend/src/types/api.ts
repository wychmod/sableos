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

// ---------------------------------------------------------------- 031：Agent 配置与依赖诊断
// 字段与 specs/031-agent-config-diagnostics/contracts/diagnostics-rest.md 的
// AgentDiagnosticsReport / ProfileView / ProviderView / ToolView / SkillView / McpView 一一对应。
// 前三个诊断类型名加了 Diagnostics 前缀，避免与既有 /profiles、/tools 视图的 ProfileView / ToolView 冲突。

/** 磁盘定义与已登记 Profile 的对照结果。 */
export type AgentDefinitionState =
  | 'MATCHES_REGISTERED'
  | 'PENDING_RELOAD'
  | 'MISSING'
  | 'INVALID'
  | 'UNKNOWN'

/** Provider 配置生效状态。 */
export type AgentProviderConfigState = 'EFFECTIVE' | 'UNCONFIGURED' | 'INVALID'

/** 凭据配置态（028）：只反映「是否配好」，不含明文；null 表示无可验证观测。 */
export type AgentCredentialStatus = 'CONFIGURED' | 'MISSING' | 'NOT_REQUIRED'

/** 依赖状态：Provider 与 MCP 共用同一口径。 */
export type AgentDependencyStatus =
  | 'AVAILABLE'
  | 'UNREACHABLE'
  | 'UNCONFIGURED'
  | 'UNCHECKED'
  | 'UNKNOWN'

/** 工具在本次诊断中的裁决状态（021）。 */
export type AgentToolState = 'EAGER' | 'DEFERRED' | 'MISSING' | 'UNAVAILABLE' | 'DENIED'

/** Skill 绑定状态（028）。 */
export type AgentSkillState = 'EFFECTIVE' | 'MISSING' | 'INVALID' | 'UNKNOWN'

/** MCP 传输类型（028）。 */
export type McpTransportType = 'STDIO' | 'STREAMABLE_HTTP'

/** MCP 配置来源（028）。 */
export type McpServerSource = 'YAML_FILE' | 'DATABASE'

/** 模型能力来源（020）。 */
export type ModelCapabilitySource = 'CONFIGURED' | 'BUILTIN_DEFAULT' | 'CONSERVATIVE_FALLBACK'

/** 对应契约 ProfileView：生效 Profile 的来源、正文可用性与运行参数。 */
export interface DiagnosticsProfileView {
  name: string
  source: string
  definitionState: AgentDefinitionState
  bodySource: string | null
  bodyAvailable: boolean | null
  maxIterations: number
  maxHistoryTurns: number
}

/** 对应契约 ProviderView。 */
export interface DiagnosticsProviderView {
  name: string | null
  model: string | null
  type: string | null
  configState: AgentProviderConfigState
  credentialStatus: AgentCredentialStatus | null
  dependencyStatus: AgentDependencyStatus
  capabilitySource: ModelCapabilitySource | null
}

/** 对应契约 ToolView。ownerServer 为空表示本地内置工具。 */
export interface DiagnosticsToolView {
  name: string
  state: AgentToolState
  ownerServer: string | null
}

/** 对应契约 SkillView。目录级问题时 name 可能为 null。 */
export interface DiagnosticsSkillView {
  name: string | null
  source: string | null
  state: AgentSkillState
  issueCode: string | null
  summary: string | null
}

/** 对应契约 McpView。无快照时 loadedToolCount / lastCheckedAt 等按 null 返回。 */
export interface DiagnosticsMcpView {
  name: string
  transport: McpTransportType | null
  source: McpServerSource | null
  status: AgentDependencyStatus
  credentialStatus: AgentCredentialStatus | null
  loadedToolCount: number | null
  lastCheckedAt: string | null
  configVersion: number | null
  stale: boolean | null
  issueCode: string | null
  summary: string | null
}

/** GET /api/v1/agents/{name}/diagnostics 的 data 载荷。 */
export interface AgentDiagnosticsReport {
  agentName: string
  observedAt: string
  profile: DiagnosticsProfileView
  provider: DiagnosticsProviderView
  tools: DiagnosticsToolView[]
  skills: DiagnosticsSkillView[]
  mcpServers: DiagnosticsMcpView[]
}

/** 030：试跑受理结果（202）。 */
export interface PreflightAcceptedView {
  runId: string
  sessionId: string
  mode: 'PREFLIGHT'
  status: string
  configVersion: string | null
  deadlineAt: string | null
}

/** 030：试跑报告中的数据来源。 */
export interface PreflightSourceView {
  toolCallId: string
  source: string
  status: string
}

/** 030：试跑报告中的计划通知渠道。 */
export interface PreflightPlannedChannelView {
  toolCallId: string | null
  channel: string
  type: string | null
}

/** 030：一次试跑测试投递的当前结论。 */
export interface PreflightTestDeliveryView {
  status: string
  toolCallId: string | null
  targetAlias: string | null
  reason: string | null
}

/** 030：工具步骤（按审计事实渲染）。 */
export interface PreflightToolStepView {
  toolCallId: string
  toolName: string
  executionMode: string
  success: boolean
  summary: string | null
}

/** 030：Hook 步骤（按审计事实渲染）。 */
export interface PreflightHookStepView {
  hookId: string
  hookName: string
  hookPoint: string
  toolCallId: string | null
  status: string
  executionMode: string
  reason: string | null
}

/** 030：GET /api/v1/agents/{name}/preflights/{runId} 的 data 载荷。 */
export interface PreflightReportView {
  runId: string
  sessionId: string
  traceId: string
  profileName: string
  mode: 'PREFLIGHT'
  config: {
    source: string
    version: string
    observedAt: string
  }
  status: string
  terminalReason: string | null
  partialOutputIncomplete: boolean
  previewText: string
  previewTruncated: boolean
  sources: PreflightSourceView[]
  plannedChannels: PreflightPlannedChannelView[]
  testDelivery: PreflightTestDeliveryView
  toolSteps: PreflightToolStepView[]
  hookSteps: PreflightHookStepView[]
  stepsTruncated: boolean
  updatedAt: string
}
