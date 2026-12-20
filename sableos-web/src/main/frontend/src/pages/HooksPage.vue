<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import PageHeader from '../components/PageHeader.vue'
import ConfirmDialog from '../components/ConfirmDialog.vue'
import StatusChip from '../components/StatusChip.vue'
import { normalizeError } from '../api/client'
import { deleteRule, listRules, saveRule, type Action, type Rule, type SavedRule, type Trigger } from '../api/operations'
import { refreshTick } from '../composables/useRefreshSignal'
import { pushToast } from '../composables/useUiFeedback'
import { t } from '../i18n'

const rules = ref<SavedRule[]>([])
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const removing = ref<SavedRule>()
const draft = ref<ReturnType<typeof editor>>()
const examples: Record<Action, object> = {
  AUDIT_LOG: { level: 'INFO' },
  RULE_VALIDATE: { maxArgumentChars: 4096 },
  NOTIFY_CHANNEL: { channelName: '', onlyOnFailure: true },
}
const triggers: Record<Trigger, string> = {
  PRE_TOOL: '工具执行前', POST_TOOL: '工具执行后', RUN_END: '运行结束时',
}
const actions: Record<Action, string> = {
  AUDIT_LOG: '记录审计日志', RULE_VALIDATE: '校验参数', NOTIFY_CHANNEL: '发送渠道通知',
}
const allowedActions = computed<Action[]>(() => draft.value?.hookPoint === 'PRE_TOOL'
  ? ['AUDIT_LOG', 'RULE_VALIDATE'] : ['AUDIT_LOG', 'NOTIFY_CHANNEL'])
let revision = 0

function editor(rule?: SavedRule) {
  return {
    id: rule?.id, name: rule?.name ?? '', description: rule?.description ?? '',
    enabled: rule?.enabled ?? false, priority: rule?.priority ?? 100,
    timeoutMs: rule?.timeoutMs ?? 2000, hookPoint: rule?.hookPoint ?? 'PRE_TOOL' as Trigger,
    actionType: rule?.actionType ?? 'AUDIT_LOG' as Action,
    config: JSON.stringify(rule?.actionConfig ?? examples.AUDIT_LOG, null, 2),
    profiles: rule?.scope.profileNames.join(', ') ?? '', tools: rule?.scope.toolNames.join(', ') ?? '',
    inputs: rule?.allowedInputFields.join(', ') ?? '', confirmed: false,
  }
}

function resetAction() {
  const form = draft.value
  if (!form) return
  if (!allowedActions.value.includes(form.actionType)) form.actionType = 'AUDIT_LOG'
  form.config = JSON.stringify(examples[form.actionType], null, 2)
  form.confirmed = false
}

function message(reason: unknown) {
  const issue = normalizeError(reason)
  return [issue.httpStatus, issue.message, issue.traceId].filter(Boolean).join(' · ')
}

async function refresh() {
  const seq = ++revision
  loading.value = true
  error.value = ''
  try {
    const result = await listRules()
    if (seq === revision) rules.value = result
  } catch (reason) {
    if (seq === revision) {
      rules.value = []
      error.value = message(reason)
    }
  } finally {
    if (seq === revision) loading.value = false
  }
}

const names = (raw: string) => raw.split(/[,，]/).map(name => name.trim()).filter(Boolean)

async function mutate(operation: () => Promise<unknown>) {
  if (saving.value) return
  saving.value = true
  try {
    await operation()
    draft.value = undefined
    pushToast(t('规则已更新'), 'success')
    await refresh()
  } catch (reason) {
    error.value = message(reason)
  } finally {
    removing.value = undefined
    saving.value = false
  }
}

async function submit() {
  const form = draft.value
  if (!form) return
  let config
  try {
    config = JSON.parse(form.config)
    if (!config || typeof config !== 'object' || Array.isArray(config)) throw new Error()
  } catch {
    error.value = t('动作配置必须是 JSON 对象。')
    return
  }
  const rule: Rule = {
    name: form.name, description: form.description, enabled: form.enabled, priority: form.priority,
    timeoutMs: form.timeoutMs, hookPoint: form.hookPoint, actionType: form.actionType,
    actionConfig: config, allowedInputFields: names(form.inputs),
    scope: { profileNames: names(form.profiles), toolNames: form.hookPoint === 'RUN_END' ? [] : names(form.tools) },
    allowExternalSideEffect: form.actionType === 'NOTIFY_CHANNEL' && form.confirmed,
  }
  await mutate(() => saveRule(rule, form.id))
}

function remove() {
  const id = removing.value?.id
  if (id) void mutate(() => deleteRule(id))
}

watch(refreshTick, refresh, { immediate: true })
</script>

<template>
  <div class="page-shell page-stack">
    <PageHeader eyebrow="Lifecycle" :title="t('Hook 规则')"
      :description="t('管理员可配置工具调用与运行结束时的动作。规则保存后立即重载，执行取决于引擎开关。')">
      <template #actions>
        <button v-if="!draft" class="btn btn--primary" :disabled="loading || !!error"
          @click="draft = editor()">{{ t('新建规则') }}</button>
      </template>
    </PageHeader>
    <div v-if="error" class="panel panel__body button-row" role="alert">
      {{ error }}
      <button v-if="!draft" class="btn btn--secondary" @click="refresh">{{ t('重试') }}</button>
    </div>
    <form v-if="draft" class="panel" @submit.prevent="submit">
      <div class="panel__head">
        <h2 class="panel__title">{{ draft.id ? t('编辑规则') : t('新建规则') }}</h2>
        <label class="opt-in"><input v-model="draft.enabled" type="checkbox" />{{ t('启用规则') }}</label>
      </div>
      <fieldset class="panel__body grid" :disabled="saving">
        <label class="form-field"><span class="form-label">{{ t('规则名称') }}</span>
          <input v-model.trim="draft.name" class="input" required pattern="[A-Za-z0-9._\-]{1,128}" maxlength="128" placeholder="audit-tools" />
        </label>
        <label class="form-field"><span class="form-label">{{ t('说明') }}</span>
          <input v-model="draft.description" class="input" maxlength="1000" />
        </label>
        <label class="form-field"><span class="form-label">{{ t('触发时机') }}</span>
          <select v-model="draft.hookPoint" class="select" @change="!allowedActions.includes(draft.actionType) && resetAction()">
            <option v-for="(label, key) in triggers" :key="key" :value="key">{{ t(label) }}</option>
          </select>
        </label>
        <label class="form-field"><span class="form-label">{{ t('动作') }}</span>
          <select v-model="draft.actionType" class="select" @change="resetAction">
            <option v-for="key in allowedActions" :key="key" :value="key">{{ t(actions[key]) }}</option>
          </select>
        </label>
        <label class="form-field"><span class="form-label">{{ t('优先级') }} · 0 – 10000</span>
          <input v-model.number="draft.priority" class="input" type="number" min="0" max="10000" required />
        </label>
        <label class="form-field"><span class="form-label">{{ t('超时') }} · ms</span>
          <input v-model.number="draft.timeoutMs" class="input" type="number" min="100" required />
        </label>
        <label class="form-field"><span class="form-label">{{ t('Agent 范围') }}</span>
          <input v-model="draft.profiles" class="input" :placeholder="t('逗号分隔，留空表示全部')" />
        </label>
        <label v-if="draft.hookPoint !== 'RUN_END'" class="form-field"><span class="form-label">{{ t('工具范围') }}</span>
          <input v-model="draft.tools" class="input" :placeholder="t('逗号分隔，留空表示全部')" />
        </label>
        <label class="form-field wide"><span class="form-label">{{ t('允许读取的字段') }}</span>
          <input v-model="draft.inputs" class="input" :placeholder="t('逗号分隔')" />
        </label>
        <label class="form-field wide"><span class="form-label">{{ t('动作配置') }} · JSON</span>
          <textarea v-model="draft.config" spellcheck="false" class="textarea" @input="draft.confirmed = false" />
        </label>
        <label v-if="draft.actionType === 'NOTIFY_CHANNEL'" class="opt-in wide">
          <input v-model="draft.confirmed" type="checkbox" required />{{ t('确认允许向指定渠道发送通知') }}
        </label>
        <div class="button-row wide">
          <button class="btn btn--primary">{{ t('保存') }}</button>
          <button type="button" class="btn btn--secondary" @click="draft = undefined; error = ''">{{ t('取消') }}</button>
        </div>
      </fieldset>
    </form>
    <section v-else-if="!error" class="panel">
      <div class="panel__head">
        <h2 class="panel__title">{{ t('全部规则') }} · {{ rules.length }}</h2>
        <button class="btn btn--secondary" :disabled="loading || saving" @click="refresh">{{ t('刷新') }}</button>
      </div>
      <p v-if="loading" class="panel__body">{{ t('加载中…') }}</p>
      <p v-else-if="!rules.length" class="panel__body">{{ t('还没有规则。新规则默认停用。') }}</p>
      <article v-for="rule in rules" v-else :key="rule.id" class="panel__body">
        <div>
          <div class="button-row">
            <b>{{ rule.name }}</b>
            <StatusChip :tone="rule.enabled ? 'success' : 'neutral'" :label="rule.enabled ? t('已启用') : t('已停用')" />
          </div>
          <p>{{ t(triggers[rule.hookPoint]) }} · {{ t(actions[rule.actionType]) }} · {{ t('优先级') }} {{ rule.priority }}</p>
          <p class="panel__meta">{{ rule.description }}</p>
        </div>
        <div class="button-row">
          <button class="btn btn--secondary" :disabled="saving" @click="draft = editor(rule)">{{ t('编辑') }}</button>
          <button class="btn btn--ghost" :disabled="saving" @click="removing = rule">{{ t('删除') }}</button>
        </div>
      </article>
    </section>
    <ConfirmDialog :open="!!removing" :title="t('删除规则')" :pending="saving" danger
      :description="t('确认删除规则 {name}？此操作无法撤销。', { name: removing?.name ?? '' })"
      :confirm-label="t('删除')" @cancel="removing = undefined" @confirm="remove" />
  </div>
</template>

<style scoped>
.panel { overflow-wrap: anywhere; color: var(--text-secondary); font-size: var(--fs-13); }
.grid { border: 0; margin: 0; min-width: 0; display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; }
.wide { grid-column: 1 / -1; }
.textarea { font: 13px/1.6 var(--font-mono); }
article { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; border-bottom: 1px solid var(--border); }
article:last-child { border: 0; }
b { color: var(--text); }
article p { margin-top: 6px; }
@media (max-width: 650px) { .grid { grid-template-columns: minmax(0, 1fr); } }
</style>
