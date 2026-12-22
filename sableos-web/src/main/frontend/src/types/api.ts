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

/**
 * 045 `TOOL_OUTPUT` 事件负载（后端 `RunEventToolOutputPublisher` 的固定形状）。
 *
 * <p>049（N-3）：`stream` 必须进类型，管理台要按通道分别保留、分别渲染——两路混在同一个字符串里
 * 就违背了 FR-017 的「每通道最多保留最后 4096 字符」。
 */
export interface ToolOutputStreamPayload {
  toolCallId: string
  toolName: string
  /** 后端 `ToolOutputStream.wireName()`：`stdout` / `stderr`。 */
  stream: 'stdout' | 'stderr'
  seq: number
  text: string
  redacted: boolean
  /** 只在发布上限提示段出现。 */
  truncated?: boolean
}

// 035：按 runId 的五项计数，口径见后端 RunSummary（REAL 只代表真正进入工具 execute()）。
export interface RunSummaryView {
  llmCallCount: number
  attemptCount: number
  retryCount: number
  toolExecutedCount: number
  toolDeniedCount: number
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
  summary?: RunSummaryView | null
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

// ---------------------------------------------------------------- 024 / 036：会话任务清单
// 字段与 sableos-web 的 SessionTodoView / TodoItemView 一一对应。**status 是小写**，
// 取值以 core 的 SessionTodoItem 常量为准（pending / in_progress / completed），
// 不要按展示需要改成大写，否则与 todo_write 的既有契约脱节。

/** 清单单项状态（与 SessionTodoItem 常量一致）。 */
export type TodoItemStatus = 'pending' | 'in_progress' | 'completed'

/** 会话任务清单的单条待办（SessionTodoView.TodoItemView）。 */
export interface TodoItemView {
  content: string
  status: TodoItemStatus
  /** 仅 in_progress 时有意义；其余状态按 null 处理。 */
  activeForm: string | null
}

/** GET /api/v1/sessions/{sessionId}/todos 的 data 载荷（SessionTodoView）。 */
export interface SessionTodoView {
  sessionId: string
  /** 从未写入或已清空时为空数组，不是 null。 */
  items: TodoItemView[]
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
  // 042：审批的 diff 预览。只有文件类写工具（write_file / edit_file / multi_edit）才有；
  // 其余工具与旧载荷是 null。预览**不参与**批准判定，只是「批准前看得见改什么」。
  diffPreview: string | null
  diffPreviewTruncated: boolean | null
  diffPreviewRedacted: boolean | null
  /** 与 025 审批绑定串 `file:<实路径>@<写前哈希>#<diffSha>` 的 `#` 分量同值。 */
  diffFingerprint: string | null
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

// ---------------------------------------------------------------- 6.4：管理台运维面（通知渠道 / 沙箱白名单 / 记忆条目 / 会话搜索）
// 字段与 sableos-web 的 NotifyChannelRequest·Response、WhitelistEntryRequest·Response、
// MemoryEntryView·MemoryCandidateView、SessionPageView 一一对应。

/** GET /api/v1/notify-channels 的条目；核心阶段 type 只有 webhook。 */
export interface NotifyChannelView {
  name: string
  type: string
  url: string
  description: string | null
  config: Record<string, string>
  createdAt: string | null
  updatedAt: string | null
}

/** 新建 / 更新通知渠道的请求体（NotifyChannelRequest）。 */
export interface NotifyChannelPayload {
  name: string
  type: string
  url: string
  description: string | null
  config: Record<string, string>
}

/** 白名单类型（core 的 WhitelistType；不含 SMTP）。 */
export type WhitelistType = 'FILE_PATH' | 'SHELL_COMMAND' | 'HTTP_DOMAIN'

/** GET /api/v1/sandbox/whitelist 的条目（WhitelistEntryResponse）。 */
export interface WhitelistEntryView {
  id: number
  type: WhitelistType
  value: string
  description: string | null
  createdAt: string
  updatedAt: string
}

/** 新增白名单条目（WhitelistEntryRequest）。 */
export interface WhitelistCreatePayload {
  type: WhitelistType
  value: string
  description: string | null
}

/** 修改白名单条目；type 不可变，故不在请求体里（WhitelistUpdateRequest）。 */
export interface WhitelistUpdatePayload {
  value: string
  description: string | null
}

/** GET /api/v1/sessions/search 的 data 载荷（SessionPageView）。 */
export interface SessionPageView {
  items: SessionSummary[]
  nextCursor: string | null
  hasMore: boolean
  limit: number
}

/** 会话搜索条件（SessionQuery）；空字符串按「不筛选」处理。 */
export interface SessionSearchQuery {
  keyword?: string
  agent?: string
  status?: 'active' | 'archived'
  cursor?: string
  limit?: number
}

/** POST /api/v1/agents/{name}/memory/entries 的请求体（CreateMemoryEntryRequest）。 */
export interface CreateMemoryEntryPayload {
  scope: 'CORE' | 'ARCHIVAL'
  content: string
  category: string | null
  expiresAt: string | null
}

/** 结构化长期记忆条目（MemoryEntryView）。 */
export interface MemoryEntryView {
  entryId: string
  profileName: string
  scope: string | null
  content: string
  category: string | null
  sourceRunId: string | null
  sourceSessionId: string | null
  correlationId: string | null
  confirmedBy: string | null
  confirmedAt: string | null
  createdAt: string | null
  expiresAt: string | null
  expired: boolean
  invalidatedAt: string | null
  invalidatedBy: string | null
}

/** 记忆候选（MemoryCandidateView）。 */
export interface MemoryCandidateView {
  id: string
  profileName: string
  sourceRunId: string | null
  sourceSessionId: string | null
  extractionLlmCallId: number | null
  extractionTraceId: string | null
  factSummary: string | null
  approvedContent: string | null
  category: string | null
  suggestedScope: string | null
  targetScope: string | null
  correlationId: string | null
  status: string
  writeStage: string
  writtenEntryId: string | null
  sensitiveFlagged: boolean
  statusReason: string | null
  attemptCount: number
  suggestedExpiresAt: string | null
  expiresAt: string | null
  reviewedBy: string | null
  reviewedAt: string | null
  createdAt: string | null
  updatedAt: string | null
}

/** 批准候选的请求体（ApproveCandidateRequest）。 */
export interface ApproveCandidatePayload {
  scope: 'CORE' | 'ARCHIVAL'
  content?: string | null
  category?: string | null
  expiresAt?: string | null
}

// ---------------------------------------------------------------- 6.4：审计查询（按会话 / 按 traceId）
// 字段与 sableos-web 的 SessionAuditView / TraceAuditView / LlmCallAuditSliceView /
// ToolAuditSliceView / AuditUsageView / LlmCallAuditView / ToolInvocationAuditView 一一对应。
// createdAt 在后端由 Instant 转字符串，Instant 为空时会输出 null，故按可空处理。

/** 一条模型调用审计（LlmCallAuditView）。runId 为空时 runAssociationAvailable 为 false。 */
export interface LlmCallAuditView {
  id: number
  runId: string | null
  runAssociationAvailable: boolean
  attemptIndex: number | null
  provider: string
  model: string
  promptTokens: number | null
  completionTokens: number | null
  totalTokens: number | null
  success: boolean
  errorMessage: string | null
  durationMs: number
  createdAt: string | null
}

/**
 * 一条工具调用审计（ToolInvocationAuditView）；不含入参原文。
 *
 * 048：`inputSummary` 只承载已最小化的入参摘要（目标路径 / 参数指纹 / 操作摘要），`inputMinimized` 标明该行是否已
 * 按 048 的口径收紧过。历史原始行是 `false` / `null`——本接口从不回显入参原文。
 */
export interface ToolInvocationAuditView {
  id: number
  runId: string | null
  runAssociationAvailable: boolean
  toolCallId: string | null
  executionMode: string | null
  toolName: string
  success: boolean
  errorMessage: string | null
  durationMs: number
  createdAt: string | null
  inputMinimized: boolean
  inputSummary: string | null
}

/** 模型审计分页切片（LlmCallAuditSliceView）；nextCursor 仅 hasMore 为真时非空。 */
export interface LlmCallAuditSlice {
  items: LlmCallAuditView[]
  hasMore: boolean
  nextCursor: number | null
}

/** 工具审计分页切片（ToolAuditSliceView）；nextCursor 仅 hasMore 为真时非空。 */
export interface ToolInvocationAuditSlice {
  items: ToolInvocationAuditView[]
  hasMore: boolean
  nextCursor: number | null
}

/**
 * 一页模型审计的 Token 用量汇总（AuditUsageView）。
 *
 * <p>三态口径：null = 本页没有任何可用的上游用量；0 = 明确为零；正数 = 求和结果。
 * 缓存读写是输入 Token 的分解子口径，已包含在 promptTokens 内，页面上不得再相加。
 */
export interface AuditUsageView {
  promptTokens: number | null
  completionTokens: number | null
  totalTokens: number | null
  cacheReadTokens: number | null
  cacheWriteTokens: number | null
  llmCallCount: number
}

/** GET /api/v1/sessions/{sessionId}/audit 的 data 载荷（SessionAuditView）。 */
export interface SessionAuditView {
  sessionId: string
  llmCalls: LlmCallAuditSlice
  toolInvocations: ToolInvocationAuditSlice
  usage: AuditUsageView
}

/** GET /api/v1/audit/traces/{traceId} 的 data 载荷（TraceAuditView）。 */
export interface TraceAuditView {
  traceId: string
  llmCalls: LlmCallAuditSlice
  toolInvocations: ToolInvocationAuditSlice
  usage: AuditUsageView
}

// ---------------------------------------------------------------- 062：人格库

export type PersonaSource = 'BUILTIN' | 'CUSTOM'

export interface PersonaView {
  id: string
  name: string
  category: string
  summary: string
  tags: string[]
  version: number
  recommendedTools: string[]
  recommendedSettings: Record<string, unknown>
  body: string
  source: PersonaSource
  readonly: boolean
}

export interface PersonaDiagnosticView {
  id: string
  code: string
  message: string
}

export interface PersonaListResponse {
  items: PersonaView[]
  diagnostics: PersonaDiagnosticView[]
}

export interface PersonaQuery {
  source?: PersonaSource | ''
  category?: string
  keyword?: string
}

export interface UpsertPersonaPayload {
  id?: string
  name: string
  category: string
  summary: string
  tags: string[]
  version: number
  recommendedTools: string[]
  recommendedSettings: Record<string, unknown>
  body: string
}

export interface PersonaProviderSelection {
  name: string
  model: string
}

export interface PersonaInstantiatePayload {
  agentName: string
  provider: PersonaProviderSelection
  tools: string[] | null
  description: string | null
  previewOnly: boolean
}

export interface PersonaInstantiationView {
  personaId: string
  source: PersonaSource
  agentName: string
  agentMarkdown: string
  warnings: string[]
  previewOnly: boolean
  created: boolean
}

/** 审计查询的分页参数：两张表各有一套游标，互不影响。 */
export interface AuditQueryOptions {
  llmLimit?: number
  llmBefore?: number | null
  toolLimit?: number
  toolBefore?: number | null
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

// ---------------------------------------------------------------- 063 知识库
export interface KnowledgeBaseView {
  id: string
  name: string
  description: string | null
  embeddingProvider: string | null
  embeddingModel: string | null
  embeddingDim: number | null
  chunkSize: number
  chunkOverlap: number
  activeGenerationId: string | null
  status: string
  createdAt: string | null
  updatedAt: string | null
  documentCount: number
  totalBytes: number
  chunkCount: number
  generationStatus: string | null
  generationNo: number | null
}

export interface KnowledgeCreatePayload {
  id?: string | null
  name: string
  description?: string | null
  embeddingProvider?: string | null
  embeddingModel?: string | null
  embeddingDim?: number | null
  chunkSize?: number | null
  chunkOverlap?: number | null
}

export interface KnowledgeDocumentView {
  id: string
  kbId: string
  path: string
  title: string | null
  contentType: string | null
  sha256: string
  sizeBytes: number
  status: string
  errorSummary: string | null
  createdAt: string | null
  updatedAt: string | null
}

export interface KnowledgeGenerationView {
  id: string
  kbId: string
  generationNo: number
  status: string
  embeddingDim: number | null
  docCount: number
  chunkCount: number
  errorSummary: string | null
  createdAt: string | null
  activatedAt: string | null
}

export interface KnowledgeIngestView {
  kbId: string
  documentId: string
  sha256: string
  deduplicated: boolean
  generationId: string | null
  generationStatus: string
  chunkCount: number
}

export interface KnowledgeHitView {
  citation: string
  kbId: string
  docId: string
  docPath: string
  title: string | null
  headingPath: string | null
  chunkIndex: number
  startLine: number
  endLine: number
  startPage: number | null
  endPage: number | null
  content: string
  tokenEstimate: number
  score: number
  keywordRank: number | null
  vectorRank: number | null
  explanation: string | null
}

export interface KnowledgeSearchView {
  kbId: string
  generationId: string | null
  degraded: boolean
  degradeReason: string | null
  hits: KnowledgeHitView[]
  elapsedMs: number
  message: string
}
