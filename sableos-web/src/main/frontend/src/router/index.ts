import { createRouter, createWebHistory } from 'vue-router'
import { t } from '../i18n'

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    {
      path: '/',
      name: 'overview',
      component: () => import('../pages/OverviewPage.vue'),
      meta: { title: '系统总览' },
    },
    {
      path: '/sessions',
      name: 'sessions',
      component: () => import('../pages/SessionsPage.vue'),
      meta: { title: '会话' },
    },
    {
      path: '/agents',
      name: 'agents',
      component: () => import('../pages/AgentsPage.vue'),
      meta: { title: 'Agents' },
    },
    {
      path: '/personas',
      name: 'personas',
      component: () => import('../pages/PersonasPage.vue'),
      meta: { title: '人格库' },
    },
    {
      path: '/schedules',
      name: 'schedules',
      component: () => import('../pages/SchedulesPage.vue'),
      meta: { title: '定时任务' },
    },
    {
      path: '/agents/:name/diagnostics',
      name: 'agent-diagnostics',
      component: () => import('../pages/AgentDiagnosticsPage.vue'),
      meta: { title: 'Agent 诊断' },
    },
    {
      path: '/agents/:name',
      name: 'agent-detail',
      component: () => import('../pages/AgentDetailPage.vue'),
      meta: { title: 'Agent 详情' },
    },
    {
      path: '/tools',
      name: 'tools',
      component: () => import('../pages/ToolsPage.vue'),
      meta: { title: '工具' },
    },
    {
      path: '/memory',
      name: 'memory',
      component: () => import('../pages/MemoryPage.vue'),
      meta: { title: '记忆' },
    },
    {
      path: '/knowledge',
      name: 'knowledge',
      component: () => import('../pages/KnowledgePage.vue'),
      meta: { title: '知识库' },
    },
    {
      path: '/notify-channels',
      name: 'notify-channels',
      component: () => import('../pages/NotifyChannelsPage.vue'),
      meta: { title: '通知渠道' },
    },
    {
      path: '/sandbox-whitelist',
      name: 'sandbox-whitelist',
      component: () => import('../pages/SandboxWhitelistPage.vue'),
      meta: { title: '沙箱白名单' },
    },
    {
      path: '/operations',
      name: 'operations',
      component: () => import('../pages/OperationsPage.vue'),
      meta: { title: '运行详情' },
    },
    {
      path: '/hooks',
      name: 'hooks',
      component: () => import('../pages/HooksPage.vue'),
      meta: { title: 'Hook 规则' },
    },
    {
      path: '/audit',
      name: 'audit',
      component: () => import('../pages/AuditPage.vue'),
      meta: { title: '审计查询' },
    },
    {
      path: '/:pathMatch(.*)*',
      redirect: '/',
    },
  ],
  scrollBehavior: () => ({ top: 0 }),
})

router.afterEach((to) => {
  const title = typeof to.meta.title === 'string' ? t(to.meta.title) : t('控制台')
  document.title = t('{title} · SableOS 管理台', { title })
})

export default router
