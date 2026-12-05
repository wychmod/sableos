<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import AppIcon from '../components/AppIcon.vue'
import EmptyState from '../components/EmptyState.vue'
import ErrorState from '../components/ErrorState.vue'
import PageHeader from '../components/PageHeader.vue'
import SkeletonBlock from '../components/SkeletonBlock.vue'
import StatusChip from '../components/StatusChip.vue'
import { normalizeError, type ApiError } from '../api/client'
import { getAgentDiagnostics } from '../api/endpoints'
import { refreshTick } from '../composables/useRefreshSignal'
import { openDiagnostics } from '../composables/useUiFeedback'
import { t } from '../i18n'
import { formatDateTime } from '../utils/format'
import type {
  AgentCredentialStatus,
  AgentDefinitionState,
  AgentDependencyStatus,
  AgentDiagnosticsReport,
  AgentProviderConfigState,
  AgentSkillState,
  AgentToolState,
  ModelCapabilitySource,
} from '../types/api'

type ChipTone = 'success' | 'failure' | 'warning' | 'neutral' | 'accent'

// 状态色只决定观感，不参与语义判断。
const DEFINITION_TONES: Record<AgentDefinitionState, ChipTone> = {
  MATCHES_REGISTERED: 'success',
  PENDING_RELOAD: 'warning',
  MISSING: 'failure',
  INVALID: 'failure',
  UNKNOWN: 'neutral',
}

const PROVIDER_CONFIG_TONES: Record<AgentProviderConfigState, ChipTone> = {
  EFFECTIVE: 'success',
  UNCONFIGURED: 'warning',
  INVALID: 'failure',
}

const DEPENDENCY_TONES: Record<AgentDependencyStatus, ChipTone> = {
  AVAILABLE: 'success',
  UNREACHABLE: 'failure',
  UNCONFIGURED: 'warning',
  UNCHECKED: 'warning',
  UNKNOWN: 'neutral',
}

const TOOL_TONES: Record<AgentToolState, ChipTone> = {
  EAGER: 'success',
  DEFERRED: 'accent',
  MISSING: 'failure',
  UNAVAILABLE: 'warning',
  DENIED: 'failure',
}

const SKILL_TONES: Record<AgentSkillState, ChipTone> = {
  EFFECTIVE: 'success',
  MISSING: 'failure',
  INVALID: 'failure',
  UNKNOWN: 'neutral',
}

const CREDENTIAL_TONES: Record<string, ChipTone> = {
  CONFIGURED: 'success',
  MISSING: 'failure',
  NOT_REQUIRED: 'neutral',
}

const CAPABILITY_TONES: Record<ModelCapabilitySource, ChipTone> = {
  CONFIGURED: 'accent',
  BUILTIN_DEFAULT: 'success',
  CONSERVATIVE_FALLBACK: 'warning',
}

// 后端新增枚举时，未登记的值回落到 neutral，不让页面因未知状态报错。
const definitionTone = (state: AgentDefinitionState): ChipTone =>
  DEFINITION_TONES[state] ?? 'neutral'
const providerConfigTone = (state: AgentProviderConfigState): ChipTone =>
  PROVIDER_CONFIG_TONES[state] ?? 'neutral'
const dependencyTone = (state: AgentDependencyStatus): ChipTone =>
  DEPENDENCY_TONES[state] ?? 'neutral'
const toolTone = (state: AgentToolState): ChipTone => TOOL_TONES[state] ?? 'neutral'
const skillTone = (state: AgentSkillState): ChipTone => SKILL_TONES[state] ?? 'neutral'
const credentialTone = (state: AgentCredentialStatus | null): ChipTone =>
  (state ? CREDENTIAL_TONES[state] : undefined) ?? 'neutral'
const capabilityTone = (source: ModelCapabilitySource | null): ChipTone =>
  (source ? CAPABILITY_TONES[source] : undefined) ?? 'neutral'

function bodyAvailabilityLabel(value: boolean | null): string {
  if (value === null) return t('无法确认')
  return value ? t('可用') : t('不可用')
}

function bodyAvailabilityTone(value: boolean | null): ChipTone {
  if (value === null) return 'neutral'
  return value ? 'success' : 'failure'
}

const route = useRoute()
const agentName = computed(() => String(route.params.name ?? ''))
const detailPath = computed(() => `/agents/${encodeURIComponent(agentName.value)}`)

const report = shallowRef<AgentDiagnosticsReport | null>(null)
const loading = ref(false)
const loadError = shallowRef<ApiError | null>(null)

/**
 * 请求序号：切换 Agent、退出或并发刷新时自增。
 * 迟到的旧响应序号不匹配即丢弃，保证较慢的旧请求不会覆盖当前目标。
 */
let loadToken = 0

async function load(force = false): Promise<void> {
  if (!agentName.value) return
  if (loading.value && !force) return
  const token = ++loadToken
  loading.value = true
  loadError.value = null
  try {
    const result = await getAgentDiagnostics(agentName.value)
    if (token !== loadToken) return
    report.value = result
  } catch (error) {
    if (token !== loadToken) return
    const apiError = normalizeError(error)
    // 401/403 代表身份或目标权限已不可用，旧报告必须立刻清掉，绝不能继续展示上一份数据。
    if (apiError.httpStatus === 401 || apiError.httpStatus === 403) {
      report.value = null
    }
    loadError.value = apiError
  } finally {
    if (token === loadToken) {
      loading.value = false
    }
  }
}

const errorTitle = computed(() => {
  switch (loadError.value?.httpStatus) {
    case 401:
      return t('需要认证后才能查看诊断')
    case 403:
      return t('无权查看该 Agent 的诊断')
    case 404:
      return t('该 Agent 未注册或已被删除')
    case 409:
      return t('配置正在变化，请稍后重试')
    default:
      return t('诊断报告加载失败')
  }
})

watch(agentName, () => {
  loadToken++
  report.value = null
  loadError.value = null
  loading.value = false
  void load()
})

watch(refreshTick, () => {
  void load(true)
})

onMounted(() => {
  void load()
})

onBeforeUnmount(() => {
  // 退出页面时让仍在途的请求失效，并释放旧报告，避免返回时闪出过期内容。
  loadToken++
  report.value = null
})
</script>

<template>
  <div class="page-shell page-stack diagnostics-page">
    <PageHeader
      eyebrow="Agent diagnostics / 031"
      :title="report?.agentName ?? agentName"
      :description="t('实际生效的 Profile、Provider、工具、Skill 与 MCP 依赖；只读查询，不触发 /info 或模型探测。')"
    >
      <template #actions>
        <RouterLink class="btn btn--secondary btn--sm" :to="detailPath">
          <AppIcon name="chevron-right" size="14" />
          {{ t('返回详情') }}
        </RouterLink>
        <button
          type="button"
          class="btn btn--secondary btn--sm"
          :disabled="loading"
          @click="load(true)"
        >
          <AppIcon name="refresh" size="14" :class="{ spinning: loading }" />
          {{ loading ? t('刷新中') : t('刷新') }}
        </button>
      </template>
    </PageHeader>

    <div v-if="loading && !report" class="diag-skeleton">
      <SkeletonBlock width="100%" height="120px" />
      <SkeletonBlock width="100%" height="180px" />
      <SkeletonBlock width="100%" height="240px" />
    </div>

    <ErrorState
      v-else-if="loadError"
      :title="errorTitle"
      :error="loadError"
      @retry="load(true)"
      @inspect="openDiagnostics(loadError)"
    />

    <template v-else-if="report">
      <div class="observed-strip">
        <span class="eyebrow">{{ t('观察时间') }}</span>
        <span class="observed-strip__value mono">{{ formatDateTime(report.observedAt) }}</span>
        <span class="observed-strip__hint">{{ t('本次查询的服务端观察时间') }}</span>
      </div>

      <!-- 生效 Profile -->
      <section class="panel">
        <header class="panel__head">
          <div class="panel__title-group">
            <h2 class="panel__title">{{ t('生效 Profile') }}</h2>
            <span class="panel__meta">{{ t('来源、正文可用性与运行参数') }}</span>
          </div>
          <StatusChip
            :label="report.profile.definitionState"
            :tone="definitionTone(report.profile.definitionState)"
          />
        </header>
        <div class="panel__body">
          <dl class="kv-grid">
            <div class="kv-cell">
              <dt>{{ t('名称') }}</dt>
              <dd class="mono">{{ report.profile.name }}</dd>
            </div>
            <div class="kv-cell">
              <dt>{{ t('来源') }}</dt>
              <dd class="mono">{{ report.profile.source || '—' }}</dd>
            </div>
            <div class="kv-cell">
              <dt>{{ t('正文来源') }}</dt>
              <dd class="mono">{{ report.profile.bodySource || '—' }}</dd>
            </div>
            <div class="kv-cell">
              <dt>{{ t('正文可用') }}</dt>
              <dd>
                <StatusChip
                  :label="bodyAvailabilityLabel(report.profile.bodyAvailable)"
                  :tone="bodyAvailabilityTone(report.profile.bodyAvailable)"
                />
              </dd>
            </div>
            <div class="kv-cell">
              <dt>{{ t('最大迭代次数') }}</dt>
              <dd class="mono">{{ report.profile.maxIterations }}</dd>
            </div>
            <div class="kv-cell">
              <dt>{{ t('最大历史轮数') }}</dt>
              <dd class="mono">{{ report.profile.maxHistoryTurns }}</dd>
            </div>
          </dl>
        </div>
      </section>

      <!-- Provider -->
      <section class="panel">
        <header class="panel__head">
          <div class="panel__title-group">
            <h2 class="panel__title">Provider</h2>
            <span class="panel__meta">{{ t('模型、配置、凭据与依赖状态') }}</span>
          </div>
          <StatusChip
            :label="report.provider.configState"
            :tone="providerConfigTone(report.provider.configState)"
          />
        </header>
        <div class="panel__body">
          <dl class="kv-grid">
            <div class="kv-cell">
              <dt>{{ t('名称') }}</dt>
              <dd class="mono">{{ report.provider.name || '—' }}</dd>
            </div>
            <div class="kv-cell">
              <dt>{{ t('模型') }}</dt>
              <dd class="mono">{{ report.provider.model || '—' }}</dd>
            </div>
            <div class="kv-cell">
              <dt>{{ t('类型') }}</dt>
              <dd class="mono">{{ report.provider.type || '—' }}</dd>
            </div>
            <div class="kv-cell">
              <dt>{{ t('凭据状态') }}</dt>
              <dd>
                <StatusChip
                  v-if="report.provider.credentialStatus"
                  :label="report.provider.credentialStatus"
                  :tone="credentialTone(report.provider.credentialStatus)"
                />
                <span v-else class="muted">—</span>
              </dd>
            </div>
            <div class="kv-cell">
              <dt>{{ t('依赖状态') }}</dt>
              <dd>
                <StatusChip
                  :label="report.provider.dependencyStatus"
                  :tone="dependencyTone(report.provider.dependencyStatus)"
                />
              </dd>
            </div>
            <div class="kv-cell">
              <dt>{{ t('能力来源') }}</dt>
              <dd>
                <StatusChip
                  v-if="report.provider.capabilitySource"
                  :label="report.provider.capabilitySource"
                  :tone="capabilityTone(report.provider.capabilitySource)"
                />
                <span v-else class="muted">—</span>
              </dd>
            </div>
          </dl>
        </div>
      </section>

      <!-- 工具 -->
      <section class="panel">
        <header class="panel__head">
          <div class="panel__title-group">
            <h2 class="panel__title">{{ t('工具') }}</h2>
            <span class="panel__meta">
              {{ t('按 Agent 声明解析的授权与可用状态') }} · {{ report.tools.length }}
            </span>
          </div>
        </header>
        <div class="panel__body">
          <div v-if="report.tools.length" class="table-scroll">
            <table class="diag-table">
              <thead>
                <tr>
                  <th>{{ t('名称') }}</th>
                  <th>{{ t('状态') }}</th>
                  <th>{{ t('归属服务') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="tool in report.tools" :key="tool.name">
                  <td class="mono">{{ tool.name }}</td>
                  <td>
                    <StatusChip :label="tool.state" :tone="toolTone(tool.state)" />
                  </td>
                  <td class="mono">{{ tool.ownerServer || '—' }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <div v-else class="diag-empty">
            <EmptyState
              :title="t('没有关联工具')"
              :description="t('该 Agent 当前没有声明或可用的工具。')"
              icon="tools"
            />
          </div>
        </div>
      </section>

      <!-- Skill -->
      <section class="panel">
        <header class="panel__head">
          <div class="panel__title-group">
            <h2 class="panel__title">Skill</h2>
            <span class="panel__meta">
              {{ t('受控相对软链接的绑定与解析结果') }} · {{ report.skills.length }}
            </span>
          </div>
        </header>
        <div class="panel__body">
          <div v-if="report.skills.length" class="table-scroll">
            <table class="diag-table">
              <thead>
                <tr>
                  <th>{{ t('名称') }}</th>
                  <th>{{ t('来源') }}</th>
                  <th>{{ t('状态') }}</th>
                  <th>{{ t('问题码') }}</th>
                  <th>{{ t('摘要') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(skill, index) in report.skills" :key="`${skill.name ?? 'dir'}-${index}`">
                  <td class="mono">{{ skill.name || t('（目录级问题）') }}</td>
                  <td class="mono">{{ skill.source || '—' }}</td>
                  <td>
                    <StatusChip :label="skill.state" :tone="skillTone(skill.state)" />
                  </td>
                  <td class="mono">{{ skill.issueCode || '—' }}</td>
                  <td class="diag-summary">{{ skill.summary || '—' }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <div v-else class="diag-empty">
            <EmptyState
              :title="t('没有绑定 Skill')"
              :description="t('该 Agent 的 skills/ 下没有可读取的绑定。')"
              icon="tools"
            />
          </div>
        </div>
      </section>

      <!-- MCP -->
      <section class="panel">
        <header class="panel__head">
          <div class="panel__title-group">
            <h2 class="panel__title">MCP</h2>
            <span class="panel__meta">
              {{ t('关联服务的传输、来源与最近观测状态') }} · {{ report.mcpServers.length }}
            </span>
          </div>
        </header>
        <div class="panel__body">
          <div v-if="report.mcpServers.length" class="table-scroll">
            <table class="diag-table diag-table--mcp">
              <thead>
                <tr>
                  <th>{{ t('名称') }}</th>
                  <th>{{ t('传输') }}</th>
                  <th>{{ t('来源') }}</th>
                  <th>{{ t('状态') }}</th>
                  <th>{{ t('凭据状态') }}</th>
                  <th>{{ t('已加载工具') }}</th>
                  <th>{{ t('最近检查') }}</th>
                  <th>{{ t('配置版本') }}</th>
                  <th>{{ t('陈旧观测') }}</th>
                  <th>{{ t('问题码') }}</th>
                  <th>{{ t('摘要') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="server in report.mcpServers" :key="server.name">
                  <td class="mono">{{ server.name }}</td>
                  <td class="mono">{{ server.transport || '—' }}</td>
                  <td class="mono">{{ server.source || '—' }}</td>
                  <td>
                    <StatusChip :label="server.status" :tone="dependencyTone(server.status)" />
                  </td>
                  <td>
                    <StatusChip
                      v-if="server.credentialStatus"
                      :label="server.credentialStatus"
                      :tone="credentialTone(server.credentialStatus)"
                    />
                    <span v-else class="muted">—</span>
                  </td>
                  <td class="mono">{{ server.loadedToolCount ?? '—' }}</td>
                  <td class="mono">{{ formatDateTime(server.lastCheckedAt) }}</td>
                  <td class="mono">{{ server.configVersion ?? '—' }}</td>
                  <td>
                    <StatusChip
                      v-if="server.stale === true"
                      :label="t('是（旧观测）')"
                      tone="warning"
                    />
                    <span v-else-if="server.stale === false">{{ t('否') }}</span>
                    <span v-else class="muted">—</span>
                  </td>
                  <td class="mono">{{ server.issueCode || '—' }}</td>
                  <td class="diag-summary">{{ server.summary || '—' }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <div v-else class="diag-empty">
            <EmptyState
              :title="t('没有关联的 MCP 服务')"
              :description="t('该 Agent 当前没有关联任何 MCP 服务。')"
              icon="external"
            />
          </div>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.spinning {
  animation: spin 700ms linear infinite;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

.diag-skeleton {
  display: flex;
  flex-direction: column;
  gap: var(--space-4);
}

.observed-strip {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2) var(--space-3);
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--border-subtle);
  border-radius: var(--radius-sm);
  background: #080808;
}

.observed-strip__value {
  color: var(--text);
  font-size: var(--fs-13);
}

.observed-strip__hint {
  color: var(--text-faint);
  font-size: var(--fs-11);
}

.kv-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(200px, 1fr));
  gap: var(--space-4);
}

.kv-cell {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 4px;
}

.kv-cell dt {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.kv-cell dd {
  min-width: 0;
  color: var(--text);
  font-size: var(--fs-13);
  line-height: var(--lh-20);
  overflow-wrap: anywhere;
}

.muted {
  color: var(--text-faint);
}

.table-scroll {
  overflow-x: auto;
}

.diag-table {
  width: 100%;
  border-collapse: collapse;
  font-size: var(--fs-12);
}

.diag-table--mcp {
  min-width: 880px;
}

.diag-table th,
.diag-table td {
  padding: 7px 10px;
  border-bottom: 1px solid var(--border-subtle);
  text-align: left;
  vertical-align: top;
  overflow-wrap: anywhere;
}

.diag-table th {
  color: var(--text-faint);
  font-size: 10px;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  white-space: nowrap;
}

.diag-table tbody tr:last-child td {
  border-bottom: 0;
}

.diag-summary {
  color: var(--text-secondary);
  min-width: 180px;
  max-width: 360px;
}

.diag-empty :deep(.empty-state) {
  min-height: 160px;
  padding: var(--space-6);
}

@media (max-width: 767px) {
  .kv-grid {
    grid-template-columns: 1fr;
  }
}
</style>
