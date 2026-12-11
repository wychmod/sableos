<script setup lang="ts">
import { computed, nextTick, onMounted, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AppIcon from '../components/AppIcon.vue'
import ConfirmDialog from '../components/ConfirmDialog.vue'
import CopyButton from '../components/CopyButton.vue'
import EmptyState from '../components/EmptyState.vue'
import ErrorState from '../components/ErrorState.vue'
import InteractionDrawer from '../components/InteractionDrawer.vue'
import MarkdownMessage from '../components/MarkdownMessage.vue'
import PageHeader from '../components/PageHeader.vue'
import SkeletonBlock from '../components/SkeletonBlock.vue'
import StatusChip from '../components/StatusChip.vue'
import RunProgressPanel, {
  type RunStage,
  type ToolOutputState,
  type ToolProgress,
} from '../components/RunProgressPanel.vue'
import SessionTodoPanel from '../components/SessionTodoPanel.vue'
import { ApiError, bearerToken, normalizeError } from '../api/client'
import {
  archiveSession,
  cancelRun,
  createSession,
  getRunStatus,
  getSession,
  getSessionTodos,
  listSessions,
  searchSessions,
  sendSessionMessage,
  streamSessionRun,
} from '../api/endpoints'
import { loadProfiles, profiles, profilesError, profilesLoading } from '../composables/useProfiles'
import { refreshTick } from '../composables/useRefreshSignal'
import { useRunInteractions } from '../composables/useRunInteractions'
import { openDiagnostics, pushToast, reportError } from '../composables/useUiFeedback'
import type {
  RunEvent,
  RunSummaryView,
  SessionMessage,
  SessionSummary,
  SessionTodoView,
  SessionView,
  TodoItemView,
} from '../types/api'
import { t } from '../i18n'
import { formatDateTime } from '../utils/format'

const MAX_HISTORY = 100
const MAX_MESSAGE_CHARS = 32_768
const PAGE_SIZE = 20
const RECENT_KEY = 'sableos.admin.recentSessions.v1'
/** 024 的清单写入工具名；与 `TodoTools.todoWrite` 的 `@Tool(name = ...)` 一致。 */
const TODO_WRITE_TOOL = 'todo_write'

const route = useRoute()
const router = useRouter()

const sessionInput = ref('')
const sessionInputError = ref('')
const recentIds = ref<string[]>([])
const serverSessions = ref<SessionSummary[]>([])
const sessionsLoading = ref(false)
const sessionsError = shallowRef<ApiError | null>(null)

// 026：服务端搜索与 Keyset 游标分页。无筛选条件时沿用 listSessions()（最近会话），
// 一旦给出关键词 / Agent / 状态就切到 /sessions/search；游标是后端返回的不透明串。
const searchKeyword = ref('')
const searchAgent = ref('')
const searchStatus = ref<'' | 'active' | 'archived'>('')
const nextCursor = ref<string | null>(null)
const hasMore = ref(false)
const pageCursors = ref<string[]>([])
const pageIndex = ref(0)
const currentSession = shallowRef<SessionView | null>(null)
const sessionLoading = ref(false)
const sessionError = shallowRef<ApiError | null>(null)

// 036 US1：当前会话的任务清单。只缓存「当前这一个会话」，切换会话时整体丢弃（FR-004），
// 不做跨会话复用，避免旧会话的清单在新会话下短暂可见。
const todoItems = ref<TodoItemView[]>([])
const todoLoading = ref(false)
const todoError = shallowRef<ApiError | null>(null)
/**
 * 清单请求序号：换会话或并发刷新时，迟到的旧响应直接丢弃。
 *
 * <p>切会话必须同时清空数据与作废在途请求——只清数据不清序号，旧会话的响应后到一样会写回来。
 */
let todoRequestSeq = 0

const createProfile = ref('')
const createUserId = ref('')
const creating = ref(false)
const createError = shallowRef<ApiError | null>(null)
const createNotice = ref('')

const messageDraft = ref('')
const interactiveEnabled = ref(false)
const sending = ref(false)
const sendError = shallowRef<ApiError | null>(null)
const liveText = ref('')
const liveTools = ref<ToolProgress[]>([])
/** 045：每个工具条目保留的实时输出字符数上限，避免长跑把 DOM 拖大。 */
const TOOL_OUTPUT_LIMIT = 4096
const liveStatus = ref('')
const livePartial = ref(false)
const liveTerminalReason = ref('')
const liveTerminalDetail = ref('')
const liveRunId = ref('')
// 035：运行结束摘要。只取后端计数，拿不到就保持 null（不冒充 0）。
const liveSummary = ref<RunSummaryView | null>(null)
const cancelling = ref(false)
// 041：非终态阶段与「正文是否仍由运行面板渲染」。运行成功后正文交给会话历史，
// 这里置 false 收起面板里的同一份回答；刷新失败或运行中断时保持 true。
const liveStage = ref<RunStage>('')
const liveTextVisible = ref(true)
// 041：发送前的历史长度快照。交接判定只认「本次运行新增」的助手消息，
// 否则历史里更早的同文回答会让本轮正文被错误收起（见 isLiveAnswerInHistory）。
const historyBaseline = ref(0)

const {
  activeInteraction,
  drawerOpen,
  submitting: interactionSubmitting,
  error: interactionError,
  restore: restoreWaitingInteraction,
  handleWaitingEvent,
  submit: submitInteraction,
  refresh: refreshInteraction,
  close: closeInteraction,
  reopen: reopenInteraction,
  clear: clearInteraction,
} = useRunInteractions()

const archiveOpen = ref(false)
const archiving = ref(false)
const archiveError = shallowRef<ApiError | null>(null)

const sessionInputField = ref<HTMLInputElement | null>(null)
const createProfileField = ref<HTMLSelectElement | null>(null)
const messageField = ref<HTMLTextAreaElement | null>(null)
const timeline = ref<HTMLElement | null>(null)
const knownSessionIds = new Set<string>()

const waitingForInteraction = computed(
  () => activeInteraction.value !== null || liveStatus.value === 'WAITING_INPUT',
)
const messages = computed(() => currentSession.value?.messages ?? [])
const charCount = computed(() => messageDraft.value.length)
const overLimit = computed(() => charCount.value > MAX_MESSAGE_CHARS)
const canSend = computed(
  () =>
    Boolean(currentSession.value) &&
    !sending.value &&
    !waitingForInteraction.value &&
    messageDraft.value.trim().length > 0 &&
    !overLimit.value,
)

const statusLabel = computed(() =>
  currentSession.value?.status === 'archived' ? t('archived · 已归档') : t('active · 活跃'),
)
const statusTone = computed(() =>
  currentSession.value?.status === 'archived' ? 'warning' : 'success',
)

function loadRecentIds(): void {
  try {
    const raw = localStorage.getItem(RECENT_KEY)
    if (!raw) return
    const parsed: unknown = JSON.parse(raw)
    if (!Array.isArray(parsed)) return
    recentIds.value = parsed
      .filter((value): value is string => typeof value === 'string' && value.length > 0)
      .slice(0, 8)
  } catch {
    recentIds.value = []
  }
}

function persistRecentIds(): void {
  try {
    localStorage.setItem(RECENT_KEY, JSON.stringify(recentIds.value.slice(0, 8)))
  } catch {
    // The console remains fully usable when storage is unavailable.
  }
}

function rememberSession(id: string): void {
  knownSessionIds.add(id)
  recentIds.value = [id, ...recentIds.value.filter((value) => value !== id)].slice(0, 8)
  persistRecentIds()
}

const hasFilters = computed(
  () =>
    searchKeyword.value.trim().length > 0 ||
    searchAgent.value.trim().length > 0 ||
    searchStatus.value !== '',
)

function resetPaging(): void {
  pageCursors.value = []
  pageIndex.value = 0
  nextCursor.value = null
  hasMore.value = false
}

/**
 * 列出会话：无筛选走既有的「最近会话」数组接口，有筛选走 /sessions/search。
 *
 * @param silent 静默刷新（刷新信号 / 发消息后）不显示骨架屏
 * @param cursor 指定游标；省略按当前页游标继续
 */
async function loadServerSessions(silent = false, cursor?: string): Promise<void> {
  if (!silent) sessionsLoading.value = true
  sessionsError.value = null
  const position = pageIndex.value
  // 打开第 N 页用的游标是 pageCursors[N-1]；第一页不带游标。
  const effectiveCursor =
    cursor !== undefined
      ? cursor
      : pageIndex.value > 0
        ? pageCursors.value[pageIndex.value - 1]
        : undefined
  try {
    if (hasFilters.value) {
      const page = await searchSessions({
        keyword: searchKeyword.value,
        agent: searchAgent.value,
        status: searchStatus.value || undefined,
        cursor: effectiveCursor,
        limit: PAGE_SIZE,
      })
      // 静默刷新期间用户可能已经翻页或改了条件，过期响应直接丢弃。
      if (position !== pageIndex.value) return
      serverSessions.value = page.items
      nextCursor.value = page.nextCursor
      hasMore.value = page.hasMore
    } else {
      resetPaging()
      serverSessions.value = await listSessions()
    }
  } catch (error) {
    sessionsError.value = normalizeError(error)
  } finally {
    sessionsLoading.value = false
  }
}

async function applySearch(): Promise<void> {
  resetPaging()
  await loadServerSessions()
}

async function clearSearch(): Promise<void> {
  searchKeyword.value = ''
  searchAgent.value = ''
  searchStatus.value = ''
  await applySearch()
}

async function nextPage(): Promise<void> {
  if (!hasMore.value || !nextCursor.value) return
  // pageCursors[i] 是打开第 i+1 页所用的游标；向前翻页后旧的后续游标一律丢弃。
  pageCursors.value = [...pageCursors.value.slice(0, pageIndex.value), nextCursor.value]
  pageIndex.value += 1
  await loadServerSessions(false, nextCursor.value)
}

async function previousPage(): Promise<void> {
  if (pageIndex.value === 0) return
  pageIndex.value -= 1
  const cursor = pageIndex.value === 0 ? undefined : pageCursors.value[pageIndex.value - 1]
  await loadServerSessions(false, cursor)
}

async function scrollTimelineToBottom(): Promise<void> {
  await nextTick()
  if (timeline.value) {
    timeline.value.scrollTop = timeline.value.scrollHeight
  }
}

/** 刷新 / 重新选中会话后，用 /waiting 对账并恢复等待卡片。 */
async function restoreWaitingForSession(sessionId: string): Promise<void> {
  const pending = await restoreWaitingInteraction(sessionId)
  if (pending) {
    liveRunId.value = pending.runId
    liveStatus.value = 'WAITING_INPUT'
  }
}

/** 清空清单及其加载态；每次换会话都先调用，保证不残留上一会话的任何痕迹（FR-004）。 */
function clearTodos(): void {
  todoRequestSeq += 1
  todoItems.value = []
  todoLoading.value = false
  todoError.value = null
}

/**
 * 加载会话的任务清单（FR-002 / FR-005）。
 *
 * <p>归档会话照常请求，不在这里提前拦截——后端已按 018 的会话访问边界判权，前端多拦一次只会
 * 把「有权回看」也挡掉。清单为空是正常结果（FR-003），不是错误。
 */
async function loadTodos(sessionId: string, silent = false): Promise<void> {
  const seq = ++todoRequestSeq
  if (!silent) todoLoading.value = true
  todoError.value = null
  try {
    const view: SessionTodoView = await getSessionTodos(sessionId)
    if (seq !== todoRequestSeq) return
    todoItems.value = view.items
  } catch (error) {
    // 换会话造成的作废请求不弹错，只有仍属当前会话的失败才上报。
    if (seq !== todoRequestSeq) return
    todoError.value = normalizeError(error)
    todoItems.value = []
  } finally {
    if (seq === todoRequestSeq) todoLoading.value = false
  }
}

/** 重试清单：会话在打开过程中被清空时不动。 */
function retryTodos(): void {
  if (currentSession.value) {
    void loadTodos(currentSession.value.id)
  }
}

/** 诊断清单加载失败；没有错误对象时不开空诊断面板。 */
function inspectTodoError(): void {
  if (todoError.value) {
    openDiagnostics(todoError.value)
  }
}

async function openById(rawId: string = sessionInput.value): Promise<void> {
  const id = rawId.trim()
  if (!id) {
    sessionInputError.value = t('请输入完整的会话 ID。')
    sessionInputField.value?.focus()
    return
  }

  sessionInput.value = id
  sessionInputError.value = ''
  sessionLoading.value = true
  sessionError.value = null
  sendError.value = null
  archiveError.value = null
  resetLiveProgress()
  // FR-004：先清空上一会话的清单（并作废在途请求），再按新会话加载。
  clearTodos()

  try {
    const session = await getSession(id)
    currentSession.value = session
    messageDraft.value = ''
    rememberSession(session.id)
    void router.replace({ name: 'sessions', query: { id: session.id } })
    await scrollTimelineToBottom()
    await Promise.all([restoreWaitingForSession(session.id), loadTodos(session.id)])
  } catch (error) {
    const apiError = normalizeError(error)
    currentSession.value = null
    sessionError.value = apiError
    clearTodos()
    reportError(apiError, { toast: true })
  } finally {
    sessionLoading.value = false
  }
}

async function refreshCurrentSession(silent = false): Promise<boolean> {
  if (!currentSession.value) return false
  const id = currentSession.value.id
  try {
    const session = await getSession(id)
    currentSession.value = session
    rememberSession(session.id)
    await scrollTimelineToBottom()
    // 手动刷新与刷新信号都要带上清单；清单失败不推翻会话刷新本身的结论。
    await loadTodos(id, silent)
    if (!silent) pushToast(t('会话已刷新'), 'success')
    return true
  } catch (error) {
    reportError(normalizeError(error), { toast: true })
    return false
  }
}

async function createSessionAndOpen(): Promise<void> {
  if (!createProfile.value) {
    createError.value = new ApiError(t('请选择 profile。'))
    return
  }

  creating.value = true
  createError.value = null
  createNotice.value = ''
  try {
    const session = await createSession({
      profile: createProfile.value,
      userId: createUserId.value.trim() || undefined,
    })
    const reused =
      knownSessionIds.has(session.id) ||
      recentIds.value.includes(session.id) ||
      session.messages.length > 0

    resetLiveProgress()
    clearTodos()
    currentSession.value = session
    sessionError.value = null
    sessionInput.value = session.id
    messageDraft.value = ''
    rememberSession(session.id)
    createNotice.value = reused
      ? t('已复用既有会话，载入 {count} 条历史。', { count: session.messages.length })
      : t('会话已创建并打开。')

    void router.replace({ name: 'sessions', query: { id: session.id } })
    pushToast(reused ? t('已复用既有会话') : t('会话已创建'), 'success')
    await scrollTimelineToBottom()
    await Promise.all([restoreWaitingForSession(session.id), loadTodos(session.id)])
    await loadServerSessions(true)
    await nextTick()
    messageField.value?.focus()
  } catch (error) {
    const apiError = normalizeError(error)
    createError.value = apiError
    reportError(apiError, { toast: true })
  } finally {
    creating.value = false
  }
}

async function sendMessage(): Promise<void> {
  if (!canSend.value || !currentSession.value) return
  const content = messageDraft.value
  const sessionId = currentSession.value.id
  sending.value = true
  sendError.value = null
  // 041：先记快照再清空进度（resetLiveProgress 不碰它，但顺序上更明确）。
  historyBaseline.value = currentSession.value?.messages?.length ?? 0
  resetLiveProgress()

  try {
    if (bearerToken()) {
      await streamInteractiveRun(sessionId, content)
      if (liveStatus.value && liveStatus.value !== 'COMPLETED' && liveRunId.value) {
        const status = await getRunStatus(liveRunId.value)
        liveStatus.value = status.status
        livePartial.value = status.partialOutputIncomplete
        liveTerminalReason.value = status.terminalReason ?? ''
        liveTerminalDetail.value = status.errorMessage ?? ''
        liveSummary.value = status.summary ?? null
        if (status.waitingRequestId) {
          await restoreWaitingForSession(sessionId)
          liveStage.value = 'WAITING_INPUT'
        }
      }
    } else {
      await sendSessionMessage(sessionId, content)
    }
    messageDraft.value = ''
    // 041：刷新成功且历史里确实有本次回答，才把正文交给历史渲染——只判刷新成功不够，
    // 刷新可能返回 200 但本次回答因保存失败还没落库，那时收起面板会彻底弄丢正文。
    const refreshed = await refreshCurrentSession(true)
    const handedOver = refreshed && isLiveAnswerInHistory()
    if (handedOver) {
      liveTextVisible.value = false
    }
    await loadServerSessions(true)
    if (refreshed) {
      pushToast(t('消息已发送，会话历史已更新'), 'success')
    } else {
      pushToast(t('消息已发送，但历史刷新失败'), 'error')
    }
  } catch (error) {
    const apiError = normalizeError(error)
    sendError.value = apiError
    reportError(apiError, { toast: true })
  } finally {
    sending.value = false
  }
}

/** 按勾选开关发起。显式交互在本地模式返回 403 时回退一次非交互运行。 */
async function streamInteractiveRun(sessionId: string, content: string): Promise<void> {
  const interactive = interactiveEnabled.value
  try {
    await streamSessionRun(sessionId, content, applyLiveEvent, undefined, { interactive })
  } catch (error) {
    const apiError = normalizeError(error)
    if (!interactive || apiError.httpStatus !== 403) {
      throw apiError
    }
    pushToast(t('当前模式不支持交互运行，已回退为普通运行'), 'info')
    resetLiveProgress()
    await streamSessionRun(sessionId, content, applyLiveEvent, undefined, { interactive: false })
  }
}

function applyLiveEvent(event: RunEvent): void {
  if (event.type !== 'RUN_TERMINAL' && !knownLiveType(event.type)) {
    return
  }
  liveRunId.value = event.runId
  if (event.type === 'MODEL_REQUESTED') {
    liveStage.value = 'MODEL_REQUESTED'
  }
  if (event.type === 'TEXT_DELTA' && typeof event.payload.text === 'string') {
    liveText.value += event.payload.text
    // 041：已经有正文，阶段提示让位给内容。
    liveStage.value = ''
  }
  if (event.type === 'TOOL_STARTED') {
    liveStage.value = 'TOOL_RUNNING'
    liveTools.value = [
      ...liveTools.value,
      {
        toolCallId: String(event.payload.toolCallId ?? ''),
        toolName: String(event.payload.toolName ?? ''),
        state: 'running',
        success: null,
        summary: String(event.payload.argumentPreview ?? ''),
        durationMs: null,
        truncated: false,
        decisionStatus: null,
      },
    ]
  }
  if (event.type === 'TOOL_FINISHED') {
    const id = String(event.payload.toolCallId ?? '')
    liveTools.value = liveTools.value.map((tool) =>
      tool.toolCallId === id
        ? {
            ...tool,
            state: 'done',
            success: event.payload.success === true,
            summary: String(event.payload.summary ?? ''),
            durationMs: typeof event.payload.durationMs === 'number' ? event.payload.durationMs : null,
            // 041：只在后端摘要真的被截断时置位；字段缺失按 false 处理。
            truncated: event.payload.truncated === true,
          }
        : tool,
    )
    // FR-002：清单的唯一写入入口是 todo_write，成功执行后按既有运行事件重载一次，
    // 不新增轮询。失败不刷新——写没落库，重载只会白跑一趟。
    if (
      event.payload.toolName === TODO_WRITE_TOOL &&
      event.payload.success === true &&
      event.sessionId === currentSession.value?.id
    ) {
      void loadTodos(event.sessionId, true)
    }
  }
  if (event.type === 'TOOL_OUTPUT') {
    appendToolOutput(event)
  }
  if (event.type === 'RUN_WAITING') {
    liveStatus.value = 'WAITING_INPUT'
    // 041：审批挂起与 ask_user 反问是两种等待，面板文案不同。
    liveStage.value =
      event.payload.interactionType === 'APPROVAL' ? 'WAITING_APPROVAL' : 'WAITING_INPUT'
    void handleWaitingEvent(event)
  }
  if (event.type === 'RUN_RESUMED') {
    liveStatus.value = 'RUNNING'
    liveStage.value = decisionStage(event.payload.decisionStatus)
    retagPendingTool(event)
    clearInteraction()
  }
  if (event.type === 'RUN_TERMINAL') {
    liveStatus.value = String(event.payload.status ?? '')
    livePartial.value = event.payload.partialOutputIncomplete === true
    liveTerminalReason.value = String(event.payload.terminalReason ?? '')
    liveTerminalDetail.value = String(event.payload.errorMessage ?? '')
    liveSummary.value = readSummary(event.payload.summary)
    liveStage.value = ''
    clearInteraction()
  } else if (!liveStatus.value) {
    liveStatus.value = 'RUNNING'
  }
}

/**
 * 045 / 049：把一条 `TOOL_OUTPUT` 追加到对应工具条目的对应通道。
 *
 * <p>**按通道分开存**（FR-017「每通道最多保留最后 4096 字符」）：两路拼进同一个字符串时，一条刷屏的 stdout
 * 会把 stderr 整个挤掉，而 stderr 恰恰是排障时先看的那一路。每路各自裁剪，互不影响。
 *
 * <p>未知 `stream` 一律忽略，不猜成 stdout——猜错会让读者把错误输出当成正常输出。后端已按「发布上限」限了
 * 总推送量，这里再兜一层，避免长跑把 DOM 拖大。`TOOL_FINISHED` 到达后条目的最终结果摘要照常覆盖 `summary`，
 * 增量保留在折叠块里。
 */
function appendToolOutput(event: RunEvent): void {
  const id = String(event.payload.toolCallId ?? '')
  const text = typeof event.payload.text === 'string' ? event.payload.text : ''
  const raw = event.payload.stream
  const stream: keyof ToolOutputState | null =
    raw === 'stdout' || raw === 'stderr' ? raw : null
  if (!id || !text || !stream) return
  const truncated = event.payload.truncated === true
  liveTools.value = liveTools.value.map((tool) => {
    if (tool.toolCallId !== id) return tool
    const current = tool.output ?? emptyOutput()
    const channel = current[stream]
    const merged = channel.text + text
    return {
      ...tool,
      output: {
        ...current,
        [stream]: {
          text:
            merged.length > TOOL_OUTPUT_LIMIT
              ? merged.slice(merged.length - TOOL_OUTPUT_LIMIT)
              : merged,
          truncated: channel.truncated || truncated,
        },
      },
    }
  })
}

/** 049：两路输出的空状态；分开建对象，避免两个通道共享同一个可变引用。 */
function emptyOutput(): ToolOutputState {
  return {
    stdout: { text: '', truncated: false },
    stderr: { text: '', truncated: false },
  }
}

/** 041：RUN_RESUMED 的审批结论 → 面板阶段。非审批（ask_user）没有 decisionStatus，按无阶段处理。 */
function decisionStage(decision: unknown): RunStage {
  if (decision === 'APPROVED') return 'APPROVED_EXECUTING'
  if (decision === 'DENIED') return 'DENIED'
  return ''
}

/**
 * 041：把审批结论回填到对应的工具条目。
 *
 * <p>审批型工具挂起时还没发 `TOOL_STARTED`（`ToolExecutor.executeInteractive` 在 `emitStarted` 之前挂起），
 * 所以按 `toolCallId` 找不到条目是正常情况——此时只留运行级阶段，不伪造一条工具。批准路径随后会在
 * `applyInteraction` 里补齐 `TOOL_STARTED` / `TOOL_FINISHED`；拒绝路径同样会补，且成功补上后按结论展示。
 */
function retagPendingTool(event: RunEvent): void {
  const decision = event.payload.decisionStatus
  const toolCallId = String(event.payload.toolCallId ?? '')
  if (decision !== 'APPROVED' && decision !== 'DENIED') return
  liveTools.value = liveTools.value.map((tool) =>
    tool.toolCallId === toolCallId && tool.decisionStatus == null
      ? { ...tool, decisionStatus: decision }
      : tool,
  )
}

/**
 * 041：本次运行的正文是否已经进入会话历史。
 *
 * <p>判定分两步，缺一不可：
 *
 * <ol>
 *   <li><b>只看本次运行新增的助手消息</b>：拿发送前记录的历史快照做后缀比对，历史里更早的同文回答不算数——否则
 *       「上一次问过同样的问题」会让本轮正文被错误收起，而历史里实际没有本轮回答；
 *   <li><b>逐条比对正文</b>：一次运行可以用多轮模型请求（工具调用之间各有一轮），每轮的助手文本是<b>独立一条</b>
 *       历史消息，而 {@code liveText} 是它们累计拼接的结果。因此不能用「整段全等」，而是要求「新增的助手消息按顺序
 *       拼起来后，去空白后包含本轮收到的正文」。
 * </ol>
 *
 * <p>仍然保留「按正文判定」的初衷：刷新返回 200 但保存事务失败时，历史里没有新增消息，不会误收。
 * `liveText` 为空（模型没输出正文，例如只调工具）时无需交接。
 */
function isLiveAnswerInHistory(): boolean {
  const expected = normalizeForCompare(liveText.value)
  if (!expected) return false
  if (liveStatus.value !== 'COMPLETED' || livePartial.value) return false
  const baseline = historyBaseline.value
  const current = messages.value
  // 历史变短（会话被外部改写 / 归档重开）时无法可靠做后缀比对，宁可不交接。
  if (current.length < baseline) return false
  const added = current
    .slice(baseline)
    .filter((message) => message.role === 'ASSISTANT')
    .map((message) => normalizeForCompare(message.content ?? ''))
    .join('')
  return added.includes(expected)
}

/** 去空白后再比较：SSE 增量与落库正文的换行 / 缩进处理可能不同，但语义相同。 */
function normalizeForCompare(text: string): string {
  return text.replace(/\s+/g, '')
}

/** 035：RUN_TERMINAL（SSE 与 JSONL 同形）里的 summary；字段缺失或类型不对时返回 null。 */
function readSummary(raw: unknown): RunSummaryView | null {
  if (!raw || typeof raw !== 'object') return null
  const value = raw as Record<string, unknown>
  const keys = [
    'llmCallCount',
    'attemptCount',
    'retryCount',
    'toolExecutedCount',
    'toolDeniedCount',
  ] as const
  if (!keys.every((key) => typeof value[key] === 'number')) return null
  return {
    llmCallCount: value.llmCallCount as number,
    attemptCount: value.attemptCount as number,
    retryCount: value.retryCount as number,
    toolExecutedCount: value.toolExecutedCount as number,
    toolDeniedCount: value.toolDeniedCount as number,
  }
}

function knownLiveType(type: string): boolean {
  return (
    // 045：工具增量输出；未知类型的跳过规则对其它消费方（如 033 的 JSONL）仍然成立。
    type === 'TOOL_OUTPUT' ||
    type === 'RUN_ACCEPTED' ||
    type === 'TEXT_DELTA' ||
    type === 'TOOL_STARTED' ||
    type === 'TOOL_FINISHED' ||
    type === 'RUN_WAITING' ||
    type === 'RUN_RESUMED' ||
    // 041：非终态阶段事件；未知类型的跳过规则对其它消费方（如 033 的 JSONL）仍然成立。
    type === 'MODEL_REQUESTED'
  )
}

async function cancelLiveRun(): Promise<void> {
  if (!liveRunId.value || cancelling.value) return
  cancelling.value = true
  try {
    await cancelRun(liveRunId.value)
    clearInteraction()
  } catch (error) {
    reportError(normalizeError(error), { toast: true })
  } finally {
    cancelling.value = false
  }
}

async function confirmArchive(): Promise<void> {
  if (!currentSession.value) return
  archiving.value = true
  archiveError.value = null

  try {
    await archiveSession(currentSession.value.id)
    currentSession.value = { ...currentSession.value, status: 'archived' }
    archiveOpen.value = false
    pushToast(t('会话已归档'), 'success')
    await refreshCurrentSession(true)
    await loadServerSessions(true)
  } catch (error) {
    const apiError = normalizeError(error)
    archiveError.value = apiError
    reportError(apiError, { toast: true })
  } finally {
    archiving.value = false
  }
}

function resetLiveProgress(): void {
  liveText.value = ''
  liveTools.value = []
  liveStatus.value = ''
  livePartial.value = false
  liveTerminalReason.value = ''
  liveTerminalDetail.value = ''
  liveRunId.value = ''
  liveSummary.value = null
  liveStage.value = ''
  liveTextVisible.value = true
  clearInteraction()
}

function clearSessionView(): void {
  currentSession.value = null
  sessionError.value = null
  sessionInput.value = ''
  sessionInputError.value = ''
  messageDraft.value = ''
  sendError.value = null
  resetLiveProgress()
  clearTodos()
  void router.replace({ name: 'sessions' })
}

async function startNewSession(): Promise<void> {
  clearSessionView()
  await nextTick()
  createProfileField.value?.focus()
}

async function focusSessionInput(): Promise<void> {
  await nextTick()
  sessionInputField.value?.focus()
}

function handleComposerKeydown(event: KeyboardEvent): void {
  if ((event.metaKey || event.ctrlKey) && event.key === 'Enter') {
    event.preventDefault()
    if (canSend.value) void sendMessage()
  }
}

function roleLabel(role: SessionMessage['role']): string {
  if (role === 'USER') return t('用户输入')
  if (role === 'ASSISTANT') return t('Agent 回复')
  return t('工具结果')
}

function roleMark(role: SessionMessage['role']): string {
  if (role === 'USER') return 'U'
  if (role === 'ASSISTANT') return 'A'
  return 'T'
}

function toolStatusLabel(message: SessionMessage): string {
  if (message.success === true) return t('执行成功')
  if (message.success === false) return t('执行失败')
  return t('状态未知')
}

function toolStatusTone(message: SessionMessage): 'success' | 'failure' | 'neutral' {
  if (message.success === true) return 'success'
  if (message.success === false) return 'failure'
  return 'neutral'
}

watch(
  profiles,
  (list) => {
    if (!createProfile.value && list.length > 0) {
      createProfile.value = list[0]?.name ?? ''
    }
  },
  { immediate: true },
)

watch(refreshTick, async () => {
  await loadProfiles(true)
  await loadServerSessions(true)
  if (currentSession.value && !sending.value) {
    await refreshCurrentSession(true)
  }
})

onMounted(async () => {
  loadRecentIds()
  await loadProfiles()
  await loadServerSessions()

  const queryId = typeof route.query.id === 'string' ? route.query.id : ''
  if (queryId) {
    sessionInput.value = queryId
    await openById(queryId)
  } else if (route.query.action === 'new') {
    await nextTick()
    createProfileField.value?.focus()
  }
})
</script>

<template>
  <div class="page-shell page-stack sessions-page">
    <PageHeader
      eyebrow="Session workspace / 02"
      :title="t('会话工作台')"
      :description="t('打开既有会话或创建新会话，查看最近历史并向 Agent 发送消息。')"
    >
      <template #actions>
        <span class="history-note">{{ t('历史接口最多返回最近 {count} 条', { count: MAX_HISTORY }) }}</span>
      </template>
    </PageHeader>

    <div class="session-layout">
      <aside class="panel session-rail" :aria-label="t('会话入口')">
        <section class="rail-section">
          <div class="rail-section__head">
            <div>
              <span class="eyebrow">Open by id</span>
              <h2 class="rail-title">{{ t('打开会话') }}</h2>
            </div>
            <span class="rail-index">01</span>
          </div>

          <form class="rail-form" @submit.prevent="openById()">
            <div class="form-field">
              <label class="form-label" for="session-id-input">{{ t('会话 ID') }}</label>
              <input
                id="session-id-input"
                ref="sessionInputField"
                v-model="sessionInput"
                class="input mono"
                placeholder="web:alice:default"
                autocomplete="off"
                :aria-invalid="Boolean(sessionInputError)"
                aria-describedby="session-id-help session-id-error"
                @input="sessionInputError = ''"
              />
            </div>
            <button type="submit" class="btn btn--primary rail-submit">
              <AppIcon name="arrow-right" size="14" />
              {{ t('打开会话') }}
            </button>
          </form>
          <p id="session-id-help" class="field-help">
            {{ t('路径参数会自动编码，支持包含冒号的完整 ID。') }}
          </p>
          <p v-if="sessionInputError" id="session-id-error" class="field-error">
            {{ sessionInputError }}
          </p>

          <form class="session-search" @submit.prevent="applySearch">
            <div class="form-field">
              <label class="form-label" for="session-search-keyword">{{ t('搜索会话') }}</label>
              <input
                id="session-search-keyword"
                v-model="searchKeyword"
                class="input"
                :placeholder="t('会话 ID / Agent / 状态 / 渠道')"
                autocomplete="off"
              />
            </div>
            <div class="form-field">
              <label class="form-label" for="session-search-agent">{{ t('按 Agent 过滤') }}</label>
              <select id="session-search-agent" v-model="searchAgent" class="select">
                <option value="">{{ t('全部 Agent') }}</option>
                <option v-for="profile in profiles" :key="profile.name" :value="profile.name">
                  {{ profile.name }}
                </option>
              </select>
            </div>
            <div class="form-field">
              <label class="form-label" for="session-search-status">{{ t('状态') }}</label>
              <select id="session-search-status" v-model="searchStatus" class="select">
                <option value="">{{ t('全部状态') }}</option>
                <option value="active">{{ t('active · 活跃') }}</option>
                <option value="archived">{{ t('archived · 已归档') }}</option>
              </select>
            </div>
            <div class="button-row search-actions">
              <button type="submit" class="btn btn--primary btn--sm" :disabled="sessionsLoading">
                <AppIcon name="search" size="13" />
                {{ t('搜索') }}
              </button>
              <button
                type="button"
                class="btn btn--ghost btn--sm"
                :disabled="sessionsLoading || !hasFilters"
                @click="clearSearch"
              >
                {{ t('清除条件') }}
              </button>
            </div>
          </form>

          <div class="recent-block">
            <div class="recent-block__head">
              <div>
                <span class="eyebrow">{{ hasFilters ? 'Search results' : 'Recent sessions' }}</span>
                <span class="recent-block__count">
                  {{
                    hasFilters
                      ? t('本页 {count} 条', { count: serverSessions.length })
                      : t('最近 {count} 条', { count: serverSessions.length })
                  }}
                </span>
              </div>
              <button
                type="button"
                class="icon-button"
                :aria-label="t('刷新会话列表')"
                :title="t('刷新会话列表')"
                :disabled="sessionsLoading"
                @click="loadServerSessions()"
              >
                <AppIcon name="refresh" size="14" />
              </button>
            </div>

            <div v-if="sessionsLoading" class="recent-loading" :aria-label="t('会话列表加载中')">
              <SkeletonBlock v-for="index in 3" :key="index" width="100%" height="38px" />
            </div>
            <div v-else-if="sessionsError" class="inline-alert inline-alert--danger rail-alert">
              <AppIcon name="alert" size="15" />
              <span>
                {{ sessionsError.message }}
                <button type="button" class="inline-alert__action" @click="loadServerSessions()">
                  {{ t('重试') }}
                </button>
              </span>
            </div>
            <p v-else-if="serverSessions.length === 0" class="field-help">
              {{
                hasFilters
                  ? t('没有符合条件的会话，换个关键词或清除条件再试。')
                  : t('还没有会话，创建一条后这里会出现。')
              }}
            </p>
            <div v-else class="recent-list">
              <button
                v-for="session in serverSessions"
                :key="session.id"
                type="button"
                class="recent-item"
                :class="{ 'recent-item--active': currentSession?.id === session.id }"
                :title="session.id"
                @click="openById(session.id)"
              >
                <span class="recent-item__body">
                  <span class="recent-item__id mono">{{ session.id }}</span>
                  <span class="recent-item__meta">
                    {{ session.profileName }} · {{ t('{count} 条', { count: session.messageCount }) }} ·
                    {{ formatDateTime(session.lastActiveAt) }}
                  </span>
                </span>
                <AppIcon name="chevron-right" size="13" />
              </button>
            </div>

            <div v-if="hasFilters" class="pager">
              <button
                type="button"
                class="btn btn--ghost btn--sm"
                :disabled="sessionsLoading || pageIndex === 0"
                @click="previousPage"
              >
                {{ t('上一页') }}
              </button>
              <span class="pager__position mono">{{ t('第 {page} 页', { page: pageIndex + 1 }) }}</span>
              <button
                type="button"
                class="btn btn--ghost btn--sm"
                :disabled="sessionsLoading || !hasMore"
                @click="nextPage"
              >
                {{ t('下一页') }}
              </button>
            </div>
          </div>
        </section>

        <div class="rail-divider" />

        <section class="rail-section">
          <div class="rail-section__head">
            <div>
              <span class="eyebrow">Create session</span>
              <h2 class="rail-title">{{ t('新建会话') }}</h2>
            </div>
            <span class="rail-index">02</span>
          </div>

          <div v-if="profilesError" class="inline-alert inline-alert--danger rail-alert">
            <AppIcon name="alert" size="15" />
            <span>
              {{ profilesError.message }}
              <span class="inline-alert__trace">traceId: {{ profilesError.traceId || '—' }}</span>
              <button type="button" class="inline-alert__action" @click="loadProfiles(true)">{{ t('重试') }}</button>
            </span>
          </div>

          <form class="rail-form" @submit.prevent="createSessionAndOpen">
            <div class="form-field">
              <label class="form-label" for="create-profile">Profile</label>
              <select
                id="create-profile"
                ref="createProfileField"
                v-model="createProfile"
                class="select"
                :disabled="creating || profilesLoading || profiles.length === 0"
              >
                <option v-if="profilesLoading" value="" disabled>{{ t('正在加载 Agent…') }}</option>
                <option v-else-if="profiles.length === 0" value="" disabled>{{ t('尚未加载任何 Agent') }}</option>
                <option v-for="profile in profiles" :key="profile.name" :value="profile.name">
                  {{ profile.name }}
                </option>
              </select>
            </div>
            <div class="form-field">
              <label class="form-label" for="create-user-id">
                userId
                <span class="optional-label">{{ t('可选') }}</span>
              </label>
              <input
                id="create-user-id"
                v-model="createUserId"
                class="input mono"
                placeholder="anonymous"
                autocomplete="off"
                :disabled="creating"
              />
            </div>
            <button
              type="submit"
              class="btn btn--secondary rail-submit"
              :disabled="creating || !createProfile"
            >
              <AppIcon name="plus" size="14" />
              {{ creating ? t('正在创建…') : t('创建并打开') }}
            </button>
          </form>

          <p class="field-help">{{ t('同一 profile + userId 会复用既有会话。') }}</p>
          <p v-if="createNotice" class="create-notice">{{ createNotice }}</p>
          <div v-if="createError" class="inline-alert inline-alert--danger rail-alert">
            <AppIcon name="alert" size="15" />
            <span>
              {{ createError.message }}
              <span class="inline-alert__trace">traceId: {{ createError.traceId || '—' }}</span>
            </span>
            <button type="button" class="inline-alert__action" @click="openDiagnostics(createError)">
              {{ t('诊断') }}
            </button>
          </div>
        </section>
      </aside>

      <section class="panel session-workspace">
        <div v-if="sessionLoading" class="workspace-loading" :aria-label="t('会话加载中')">
          <SkeletonBlock width="42%" height="18px" />
          <SkeletonBlock width="72%" height="28px" />
          <div class="workspace-loading__meta">
            <SkeletonBlock v-for="index in 5" :key="index" width="100%" height="48px" />
          </div>
          <SkeletonBlock width="100%" height="180px" />
        </div>

        <div v-else-if="sessionError?.code === 404" class="error-state session-missing" role="alert">
          <span class="empty-state__mark"><AppIcon name="alert" size="18" /></span>
          <h2 class="error-state__title">{{ t('会话不存在') }}</h2>
          <p class="error-state__description">{{ sessionError.message }}</p>
          <p class="error-state__trace">traceId: {{ sessionError.traceId || '—' }}</p>
          <div class="button-row">
            <button type="button" class="btn btn--secondary" @click="openById()">{{ t('重新打开') }}</button>
            <button type="button" class="btn btn--ghost" @click="clearSessionView">{{ t('清空当前会话') }}</button>
            <button type="button" class="btn btn--primary" @click="startNewSession">{{ t('新建会话') }}</button>
          </div>
        </div>

        <ErrorState
          v-else-if="sessionError"
          :title="t('无法加载会话')"
          :error="sessionError"
          @retry="openById()"
          @inspect="openDiagnostics(sessionError)"
        />

        <EmptyState
          v-else-if="!currentSession"
          :title="t('没有打开的会话')"
          :description="t('从左侧最近的会话里选一条，或输入完整会话 ID / 新建会话加载运行时上下文。')"
          :action-label="t('输入会话 ID')"
          icon="sessions"
          @action="focusSessionInput"
        />

        <template v-else>
          <header class="session-head">
            <div class="session-head__top">
              <div class="session-head__caption">
                <span class="eyebrow">Session runtime</span>
                <StatusChip :label="statusLabel" :tone="statusTone" />
              </div>
              <div class="button-row">
                <button
                  v-if="currentSession.status === 'active'"
                  type="button"
                  class="btn btn--danger btn--sm"
                  @click="archiveOpen = true"
                >
                  <AppIcon name="archive" size="14" />
                  {{ t('归档') }}
                </button>
                <button
                  type="button"
                  class="icon-button"
                  :aria-label="t('刷新当前会话')"
                  :title="t('刷新当前会话')"
                  @click="refreshCurrentSession()"
                >
                  <AppIcon name="refresh" size="15" />
                </button>
              </div>
            </div>

            <div class="session-id-line">
              <code>{{ currentSession.id }}</code>
              <CopyButton :value="currentSession.id" :label="t('复制会话 ID')" />
            </div>

            <dl class="session-meta">
              <div class="session-meta__item">
                <dt>Profile</dt>
                <dd class="mono">{{ currentSession.profileName }}</dd>
              </div>
              <div class="session-meta__item">
                <dt>Channel</dt>
                <dd class="mono">{{ currentSession.channel }}</dd>
              </div>
              <div class="session-meta__item">
                <dt>UserId</dt>
                <dd class="mono">{{ currentSession.userId }}</dd>
              </div>
              <div class="session-meta__item">
                <dt>Created</dt>
                <dd>{{ formatDateTime(currentSession.createdAt) }}</dd>
              </div>
              <div class="session-meta__item">
                <dt>Last active</dt>
                <dd>{{ formatDateTime(currentSession.lastActiveAt) }}</dd>
              </div>
            </dl>
          </header>

          <div v-if="currentSession.status === 'archived'" class="inline-alert inline-alert--warning archive-banner">
            <AppIcon name="archive" size="16" />
            <span>{{ t('该会话已归档。归档是软归档，历史仍可查看；后端不会阻止继续发消息。') }}</span>
          </div>

          <!-- 036 FR-005：归档会话照常渲染清单，前端不提前拦截（后端已按权放行或有 403）。 -->
          <SessionTodoPanel
            :items="todoItems"
            :loading="todoLoading"
            :error="todoError"
            @retry="retryTodos"
            @inspect="inspectTodoError"
          />

          <div class="timeline-block">
            <div class="timeline-head">
              <div class="timeline-head__title">
                <span class="eyebrow">Transcript</span>
                <span class="timeline-head__count mono">{{ t('{count} 条', { count: messages.length }) }}</span>
              </div>
              <span class="timeline-head__limit">{{ t('仅展示最近 {count} 条', { count: MAX_HISTORY }) }}</span>
            </div>

            <div ref="timeline" class="session-messages">
              <RunProgressPanel
                v-if="sending || liveStatus"
                :text="liveText"
                :tools="liveTools"
                :status="liveStatus"
                :partial="livePartial"
                :terminal-reason="liveTerminalReason"
                :terminal-detail="liveTerminalDetail"
                :summary="liveSummary"
                :stage="liveStage"
                :text-visible="liveTextVisible"
                :cancelling="cancelling"
                @cancel="cancelLiveRun"
              />
              <div v-if="messages.length === 0" class="timeline-empty">
                <span class="empty-state__mark"><AppIcon name="terminal" size="18" /></span>
                <h3 class="empty-state__title">{{ t('会话还没有消息') }}</h3>
                <p class="empty-state__description">{{ t('在下方输入内容，Agent 的回复与工具结果会依次出现在这里。') }}</p>
              </div>

              <article
                v-for="(message, index) in messages"
                :key="`${message.role}-${index}`"
                class="message-row"
                :class="`message-row--${message.role.toLowerCase()}`"
              >
                <div class="message-role">
                  <span class="message-role__mark mono">{{ roleMark(message.role) }}</span>
                  <span class="message-role__label">{{ roleLabel(message.role) }}</span>
                </div>

                <div class="message-body">
                  <template v-if="message.role !== 'TOOL'">
                    <!-- 只有助手回复走 Markdown；用户消息保持纯文本 -->
                    <div
                      v-if="message.role === 'ASSISTANT' && message.content !== null && message.content !== ''"
                      class="message-text message-text--markdown"
                    >
                      <MarkdownMessage :text="message.content" />
                    </div>
                    <p
                      v-else-if="message.role !== 'ASSISTANT' && message.content !== null && message.content !== ''"
                      class="message-text"
                    >
                      {{ message.content }}
                    </p>
                    <p v-else-if="message.role === 'ASSISTANT'" class="message-placeholder">
                      <AppIcon name="pulse" size="14" />
                      {{ t('模型发起了工具调用') }}
                    </p>
                    <p v-else class="message-placeholder">{{ t('（空消息）') }}</p>
                  </template>

                  <div
                    v-else
                    class="tool-result"
                    :class="`tool-result--${message.success === true ? 'success' : message.success === false ? 'failure' : 'neutral'}`"
                  >
                    <div class="tool-result__head">
                      <span class="tool-result__name mono">{{ message.toolName || 'unknown_tool' }}</span>
                      <StatusChip :label="toolStatusLabel(message)" :tone="toolStatusTone(message)" />
                    </div>
                    <pre class="tool-result__content">{{ message.content || t('（无工具输出）') }}</pre>
                  </div>
                </div>
              </article>
            </div>
          </div>

          <footer class="session-composer">
            <div class="composer-head">
              <label class="form-label" for="session-message-input">{{ t('发送消息') }}</label>
              <span class="char-count mono" :class="{ 'char-count--over': overLimit }">
                {{ charCount.toLocaleString('zh-CN') }} / {{ MAX_MESSAGE_CHARS.toLocaleString('zh-CN') }}
              </span>
            </div>
            <textarea
              id="session-message-input"
              ref="messageField"
              v-model="messageDraft"
              class="textarea composer-input"
              :placeholder="t('输入要发送给 Agent 的消息…')"
              :disabled="sending"
              :aria-invalid="overLimit"
              aria-describedby="message-limit-help"
              @keydown="handleComposerKeydown"
            />
            <p v-if="overLimit" class="field-error">
              {{ t('消息超过 32,768 字符上限，请删减后再发送。') }}
            </p>
            <div v-if="sending" class="composer-progress" aria-live="polite">
              <div class="loading-rule" />
              <span>
                {{
                  waitingForInteraction
                    ? t('会话正在等待交互响应，请先处理等待卡片。')
                    : t('Agent 处理中，最长等待约 60 秒。')
                }}
              </span>
            </div>
            <div
              v-if="activeInteraction && !drawerOpen"
              class="inline-alert inline-alert--warning"
            >
              <AppIcon name="clock" size="15" />
              <span>{{ t('会话正在等待交互响应，请先处理等待卡片。') }}</span>
              <button type="button" class="inline-alert__action" @click="reopenInteraction">
                {{ t('打开等待卡片') }}
              </button>
            </div>
            <div v-if="sendError" class="inline-alert inline-alert--danger">
              <AppIcon name="alert" size="15" />
              <span>
                {{ sendError.message }}
                <span class="inline-alert__trace">traceId: {{ sendError.traceId || '—' }}</span>
              </span>
              <button type="button" class="inline-alert__action" @click="openDiagnostics(sendError)">
                {{ t('诊断') }}
              </button>
            </div>
            <div class="composer-footer">
              <label class="opt-in">
                <input v-model="interactiveEnabled" type="checkbox" :disabled="sending" />
                <span>{{ t('启用交互问答与审批') }}</span>
              </label>
              <span id="message-limit-help" class="field-help">{{ t('Ctrl / ⌘ + Enter 发送') }}</span>
              <button type="button" class="btn btn--primary" :disabled="!canSend" @click="sendMessage">
                <AppIcon name="send" size="14" />
                {{
                  waitingForInteraction
                    ? t('等待交互响应')
                    : sending
                      ? t('Agent 处理中')
                      : t('发送')
                }}
              </button>
            </div>
          </footer>
        </template>
      </section>
    </div>

    <ConfirmDialog
      :open="archiveOpen"
      :title="t('归档当前会话？')"
      :description="t('归档是软归档，会话仍可查看；后端不会阻止继续发消息。')"
      :confirm-label="t('确认归档')"
      :pending="archiving"
      danger
      @cancel="archiveOpen = false"
      @confirm="confirmArchive"
    >
      <div v-if="archiveError" class="inline-alert inline-alert--danger archive-error">
        <AppIcon name="alert" size="15" />
        <span>
          {{ archiveError.message }}
          <span class="inline-alert__trace">traceId: {{ archiveError.traceId || '—' }}</span>
        </span>
        <button type="button" class="inline-alert__action" @click="openDiagnostics(archiveError)">
          {{ t('诊断') }}
        </button>
      </div>
    </ConfirmDialog>

    <InteractionDrawer
      :open="drawerOpen"
      :interaction="activeInteraction"
      :submitting="interactionSubmitting"
      :error="interactionError"
      @close="closeInteraction"
      @refresh="refreshInteraction"
      @submit="submitInteraction"
    />
  </div>
</template>

<style scoped>
.sessions-page {
  animation: page-in var(--duration-base) var(--ease-out);
}

@keyframes page-in {
  from {
    opacity: 0;
    transform: translateY(4px);
  }
}

.history-note {
  color: var(--text-faint);
  font-family: var(--font-mono);
  font-size: 10px;
  letter-spacing: 0.03em;
  white-space: nowrap;
}

.session-layout {
  display: grid;
  align-items: start;
  grid-template-columns: 320px minmax(0, 1fr);
  gap: var(--space-4);
}

.session-rail {
  display: flex;
  min-width: 0;
  flex-direction: column;
  overflow: hidden;
}

.rail-section {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding: var(--space-5);
}

.rail-section__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-3);
}

.rail-title {
  margin-top: 2px;
  color: var(--text);
  font-size: var(--fs-16);
  font-weight: 600;
  letter-spacing: -0.01em;
  line-height: var(--lh-24);
}

.rail-index {
  color: var(--text-faint);
  font-family: var(--font-mono);
  font-size: 10px;
  letter-spacing: 0.08em;
  white-space: nowrap;
}

.rail-form {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
}

.rail-submit {
  width: 100%;
  height: 36px;
}

.rail-divider {
  height: 1px;
  background: var(--border);
}

.rail-alert {
  align-items: flex-start;
}

.optional-label {
  color: var(--text-faint);
  font-size: var(--fs-11);
  font-weight: 400;
}

.create-notice {
  display: flex;
  align-items: flex-start;
  gap: var(--space-2);
  padding: 8px 10px;
  border: 1px solid rgba(34, 197, 94, 0.28);
  border-radius: var(--radius-sm);
  background: var(--success-soft);
  color: #86efac;
  font-size: var(--fs-12);
  line-height: var(--lh-18);
  overflow-wrap: anywhere;
}

.session-search {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding-top: var(--space-3);
  border-top: 1px solid var(--border-subtle);
}

.search-actions {
  margin-top: var(--space-1);
}

.pager {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  margin-top: var(--space-2);
  padding-top: var(--space-2);
  border-top: 1px solid var(--border-subtle);
}

.pager__position {
  color: var(--text-faint);
  font-size: 10px;
  white-space: nowrap;
}

.recent-block {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  margin-top: var(--space-1);
  padding-top: var(--space-3);
  border-top: 1px solid var(--border-subtle);
}

.recent-block__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}

.recent-block__count {
  color: var(--text-faint);
  font-family: var(--font-mono);
  font-size: 10px;
}

.recent-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.recent-item {
  position: relative;
  display: flex;
  width: 100%;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  padding: 7px 10px;
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--text-secondary);
  cursor: pointer;
  text-align: left;
  transition:
    background-color var(--duration-fast) var(--ease-out),
    border-color var(--duration-fast) var(--ease-out),
    color var(--duration-fast) var(--ease-out);
}

.recent-item:hover {
  background: var(--hover);
  color: var(--text);
}

.recent-item--active {
  border-color: var(--border-strong);
  background: #141414;
  color: var(--text);
}

.recent-item--active::before {
  position: absolute;
  top: 7px;
  bottom: 7px;
  left: 0;
  width: 2px;
  border-radius: var(--radius-pill);
  background: var(--accent);
  content: '';
}

.recent-item__body {
  display: flex;
  min-width: 0;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 1px;
}

.recent-item__id {
  min-width: 0;
  overflow: hidden;
  font-size: var(--fs-11);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.recent-item__meta {
  overflow: hidden;
  color: var(--text-faint);
  font-size: 10px;
  line-height: 14px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.recent-loading {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.session-workspace {
  display: flex;
  min-width: 0;
  min-height: 520px;
  flex-direction: column;
}

.session-workspace > .empty-state,
.session-workspace > .error-state {
  flex: 1 1 auto;
}

.workspace-loading {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
  padding: var(--space-5);
}

.workspace-loading__meta {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
}

.session-missing {
  min-height: 360px;
}

.session-head {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  padding: var(--space-5);
  border-bottom: 1px solid var(--border);
}

.session-head__top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
}

.session-head__caption {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.session-id-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  padding: 9px 10px;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: #080808;
}

.session-id-line code {
  min-width: 0;
  color: var(--text);
  font-family: var(--font-mono);
  font-size: var(--fs-12);
  line-height: var(--lh-18);
  overflow-wrap: anywhere;
}

.session-meta {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(132px, 1fr));
  gap: var(--space-3) var(--space-5);
}

.session-meta__item {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 1px;
}

.session-meta__item dt {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.session-meta__item dd {
  color: var(--text-secondary);
  font-size: var(--fs-12);
  line-height: var(--lh-18);
  overflow-wrap: anywhere;
}

.archive-banner {
  margin: var(--space-4) var(--space-5) 0;
}

.timeline-block {
  display: flex;
  min-height: 0;
  flex-direction: column;
}

.timeline-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  padding: var(--space-4) var(--space-5) var(--space-3);
}

.timeline-head__title {
  display: flex;
  align-items: baseline;
  gap: var(--space-3);
}

.timeline-head__count {
  color: var(--text-secondary);
  font-size: var(--fs-12);
}

.timeline-head__limit {
  color: var(--text-faint);
  font-size: var(--fs-11);
  white-space: nowrap;
}

.session-messages {
  display: flex;
  max-height: 460px;
  flex-direction: column;
  overflow-y: auto;
  padding: 0 var(--space-5) var(--space-4);
  scrollbar-gutter: stable;
}

.timeline-empty {
  display: flex;
  min-height: 220px;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: var(--space-2);
  padding: var(--space-6);
  text-align: center;
}

.message-row {
  display: grid;
  grid-template-columns: 26px minmax(0, 1fr);
  gap: var(--space-3);
  padding: var(--space-4) 0;
  border-bottom: 1px solid var(--border-subtle);
}

.message-row:last-child {
  border-bottom: 0;
}

.message-role {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
}

.message-role__mark {
  display: grid;
  width: 22px;
  height: 22px;
  border: 1px solid var(--border-strong);
  border-radius: 3px;
  background: #080808;
  color: var(--text-muted);
  font-size: 10px;
  place-items: center;
}

.message-row--user .message-role__mark {
  border-color: #4a4a4a;
  color: var(--text);
}

.message-row--assistant .message-role__mark {
  border-color: var(--accent-border);
  background: var(--accent-soft);
  color: var(--accent);
}

.message-role__label {
  color: var(--text-faint);
  font-size: 9px;
  letter-spacing: 0.04em;
  white-space: nowrap;
}

.message-body {
  min-width: 0;
  padding-top: 1px;
}

.message-text {
  color: var(--text);
  font-size: var(--fs-14);
  line-height: var(--lh-22);
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}

.message-row--assistant .message-text {
  color: #ededed;
}

/* Markdown 渲染的助手回复：块级结构自己控制白空格，不再整体 pre-wrap */
.message-text--markdown {
  white-space: normal;
}

.message-placeholder {
  display: flex;
  align-items: center;
  gap: 6px;
  color: var(--text-muted);
  font-size: var(--fs-12);
  line-height: var(--lh-18);
}

.tool-result {
  overflow: hidden;
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  background: #080808;
}

.tool-result--success {
  border-color: rgba(34, 197, 94, 0.26);
}

.tool-result--failure {
  border-color: rgba(239, 68, 68, 0.28);
}

.tool-result__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  padding: 7px 10px;
  border-bottom: 1px solid var(--border-subtle);
  background: #0b0b0b;
}

.tool-result__name {
  min-width: 0;
  color: var(--text);
  font-size: var(--fs-12);
  overflow-wrap: anywhere;
}

.tool-result__content {
  max-height: 260px;
  margin: 0;
  overflow: auto;
  padding: var(--space-3);
  color: var(--text-secondary);
  font-family: var(--font-mono);
  font-size: var(--fs-12);
  line-height: var(--lh-18);
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}

.session-composer {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  padding: var(--space-4) var(--space-5) var(--space-5);
  border-top: 1px solid var(--border);
  background: #0a0a0a;
}

.composer-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
}

.composer-input {
  min-height: 84px;
}

.char-count {
  color: var(--text-faint);
  font-family: var(--font-mono);
  font-size: var(--fs-11);
  white-space: nowrap;
}

.char-count--over {
  color: #fca5a5;
}

.composer-progress {
  display: flex;
  flex-direction: column;
  gap: 6px;
  color: var(--text-muted);
  font-size: var(--fs-12);
}

.composer-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
  margin-top: var(--space-1);
}

.archive-error {
  margin-top: var(--space-3);
}

@media (max-width: 1199px) {
  .session-layout {
    grid-template-columns: 280px minmax(0, 1fr);
  }
}

@media (max-width: 900px) {
  .session-layout {
    grid-template-columns: minmax(0, 1fr);
  }

  .session-workspace {
    min-height: 360px;
  }

  .session-messages {
    max-height: 420px;
  }
}

@media (max-width: 767px) {
  .session-head,
  .session-composer {
    padding-right: var(--space-4);
    padding-left: var(--space-4);
  }

  .timeline-head {
    padding-right: var(--space-4);
    padding-left: var(--space-4);
  }

  .session-messages {
    padding-right: var(--space-4);
    padding-left: var(--space-4);
  }

  .archive-banner {
    margin-right: var(--space-4);
    margin-left: var(--space-4);
  }

  .message-role__label {
    display: none;
  }

  .session-meta {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
