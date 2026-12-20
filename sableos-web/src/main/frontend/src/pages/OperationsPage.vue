<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { useRoute, useRouter, RouterLink } from 'vue-router'
import PageHeader from '../components/PageHeader.vue'
import StatusChip from '../components/StatusChip.vue'
import { normalizeError } from '../api/client'
import { readPanel, type RunPanels } from '../api/operations'
import { refreshTick } from '../composables/useRefreshSignal'
import { t } from '../i18n'

const route = useRoute()
const router = useRouter()
const input = ref('')
const target = computed(() => typeof route.query.runId === 'string' ? route.query.runId.trim() : '')
const sections = ['resume-verification', 'cost', 'work-orders', 'hooks'] as const
type Section = typeof sections[number]
const titles: Record<Section, string> = {
  'resume-verification': '恢复校验', cost: '模型费用', 'work-orders': '委派工单', hooks: 'Hook 执行',
}
const data = ref<Partial<RunPanels>>({})
const verification = computed(() => data.value['resume-verification'])
const cost = computed(() => data.value.cost)
const failures = reactive<Partial<Record<Section, string>>>({})
let revision = 0

async function load<K extends Section>(key: K, current: number) {
  delete failures[key]
  delete data.value[key]
  try {
    const result = await readPanel(target.value, key)
    if (current === revision) Object.assign(data.value, { [key]: result })
  } catch (error) {
    if (current !== revision) return
    const issue = normalizeError(error)
    failures[key] = [issue.httpStatus, issue.message, issue.traceId].filter(Boolean).join(' · ')
  }
}

function refresh() {
  revision++
  data.value = {}
  if (target.value) sections.forEach(key => void load(key, revision))
}

function submit() {
  if (!input.value.trim()) return
  if (target.value === input.value.trim()) refresh()
  else void router.push({ name: 'operations', query: { runId: input.value.trim() } })
}

watch(target, value => { input.value = value; refresh() }, { immediate: true })
watch(refreshTick, refresh)
</script>

<template>
  <div class="page-shell page-stack">
    <PageHeader eyebrow="Operations" :title="t('运行详情')"
      :description="t('通过 runId 核对费用、委派与恢复条件。校验只读，不会恢复运行。')" />
    <form class="button-row" @submit.prevent="submit">
      <label for="run-query" class="form-label">runId</label>
      <input id="run-query" v-model="input" class="input" autocomplete="off" required
        :placeholder="t('粘贴运行 ID')" />
      <button class="btn btn--primary" :disabled="!input.trim()">{{ t('查询') }}</button>
    </form>
    <section v-if="!target" class="panel panel__body">
      {{ t('也可以从审计查询的模型或工具记录中点开 runId。') }}
      <RouterLink to="/audit">{{ t('审计查询') }} →</RouterLink>
    </section>
    <template v-else>
      <code>{{ target }}</code>
      <div class="panels">
        <section v-for="key in sections" :key="key" class="panel">
          <div class="panel__head">
            <h2 class="panel__title">{{ t(titles[key]) }}</h2>
            <RouterLink v-if="key === 'hooks'" to="/hooks">{{ t('Hook 规则') }} →</RouterLink>
          </div>
          <div class="panel__body" aria-live="polite">
            <template v-if="failures[key]">
              <p role="alert">{{ failures[key] }}</p>
              <button class="btn btn--secondary" @click="load(key, revision)">{{ t('重试') }}</button>
            </template>
            <template v-else-if="key === 'resume-verification' && verification">
              <div class="button-row">
                <StatusChip :tone="verification.passed ? 'success' : 'warning'"
                  :label="verification.passed ? t('校验通过') : t('未通过校验')" />
                <code>{{ verification.resumable }} · {{ verification.reasonCode }}</code>
              </div>
              <p>{{ verification.explanation }}</p>
              <p v-if="verification.impactScope">{{ verification.impactScope }}</p>
              <p v-if="verification.remediation">{{ verification.remediation }}</p>
              <p>{{ t('待核验工具调用') }} · {{ verification.pendingVerificationCount }}</p>
              <code v-for="id in verification.unconfirmedToolCalls" :key="id">{{ id }}</code>
              <div v-for="check in verification.checks" :key="check.name" class="line">
                <b>{{ check.name }} · {{ check.status }}</b>
                <p class="panel__meta">{{ check.detail }}</p>
              </div>
            </template>
            <template v-else-if="key === 'cost' && cost">
              <div class="button-row">
                <StatusChip :label="cost.complete ? t('计价完整') : t('计价不完整')"
                  :tone="cost.complete ? 'success' : 'warning'" />
                {{ cost.scope }} · {{ t('失败调用') }} {{ cost.failedCallCount }}
              </div>
              <b v-for="total in cost.totals" :key="total.currency" class="price">
                {{ total.amount }} {{ total.currency }}
              </b>
              <p v-if="!cost.totals.length">{{ t('暂无可计价记录') }}</p>
              <p v-if="cost.cacheUsageAssumedZero">{{ t('缺失的缓存用量按零估算。') }}</p>
              <p v-for="note in cost.assumptions" :key="note">{{ note }}</p>
              <p v-for="(line, i) in cost.lines" :key="i" class="line">
                {{ line.provider }} / {{ line.model }} × {{ line.callCount }} · {{ line.version }}
                <b>{{ line.amount }} {{ line.currency }}</b>
              </p>
              <p v-for="(gap, i) in cost.gaps" :key="'gap' + i" class="line">
                {{ gap.provider }} / {{ gap.model }} × {{ gap.callCount }} · {{ gap.reason }}
                {{ gap.usageField }} {{ gap.pricingField }}
              </p>
            </template>
            <template v-else-if="key === 'work-orders' && data['work-orders']">
              <p v-if="!data['work-orders'].items.length">{{ t('本次运行没有委派工单。') }}</p>
              <article v-for="order in data['work-orders'].items" :key="order.workOrderId" class="line">
                <b>{{ order.taskTitle }} · {{ order.status }}</b>
                <p>{{ order.targetProfileName }} · {{ order.mode }} · {{ order.activeDurationMs }} ms ·
                  {{ order.totalTokens ?? '—' }} tokens</p>
                <code>{{ order.workOrderId }}</code>
                <p>{{ order.errorMessage || order.resultSummary }}</p>
                <RouterLink v-if="order.childRunId" :to="{ name: 'operations', query: { runId: order.childRunId } }">
                  {{ t('子运行') }} · {{ order.childRunId }} →
                </RouterLink>
              </article>
            </template>
            <template v-else-if="key === 'hooks' && data.hooks">
              <p v-if="!data.hooks.length">{{ t('本次运行没有 Hook 记录。') }}</p>
              <article v-for="hook in data.hooks" :key="hook.id" class="line">
                <b>{{ hook.hookName }} · {{ hook.status }}</b>
                <p>{{ hook.hookPoint }} · {{ hook.durationMs }} ms {{ hook.decision }}</p>
                <p v-if="hook.reason">{{ hook.reason }}</p>
              </article>
            </template>
            <p v-else>{{ t('加载中…') }}</p>
          </div>
        </section>
      </div>
    </template>
  </div>
</template>

<style scoped>
.input { flex: 1 1 160px; }
.panels { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 390px), 1fr)); gap: 16px; }
.panel__body { display: grid; gap: 12px; font-size: var(--fs-13); color: var(--text-secondary); }
.panel, .panel__body, .line { min-width: 0; }
.page-shell { overflow-wrap: anywhere; }
.line { padding-top: 12px; border-top: 1px solid var(--border); }
b { color: var(--text); }
.price { font: 600 22px var(--font-mono); }
a { color: var(--accent); }
</style>
