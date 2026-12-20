import { createRouter, createWebHistory } from 'vue-router'

const routes = [
  { path: '/login', name: 'login', component: () => import('../views/Login.vue') },
  {
    path: '/',
    component: () => import('../layout/Layout.vue'),
    redirect: '/devices',
    children: [
      { path: 'devices', name: 'devices', component: () => import('../views/Devices.vue'), meta: { title: '设备管理' } },
      { path: 'groups', name: 'groups', component: () => import('../views/Groups.vue'), meta: { title: '分组管理' } },
      { path: 'assets', name: 'assets', component: () => import('../views/Assets.vue'), meta: { title: '素材管理' } },
      { path: 'plans', name: 'plans', component: () => import('../views/Plans.vue'), meta: { title: '播放策略' } },
      { path: 'config', name: 'config', component: () => import('../views/Config.vue'), meta: { title: '系统配置' } },
      { path: 'versions', name: 'versions', component: () => import('../views/Versions.vue'), meta: { title: '版本管理' } },
      { path: 'logs', name: 'logs', component: () => import('../views/Logs.vue'), meta: { title: '业务日志' } },
      { path: 'device-logs', name: 'device-logs', component: () => import('../views/DeviceLogs.vue'), meta: { title: '设备日志' } }
    ]
  }
]

const router = createRouter({ history: createWebHistory(), routes })

router.beforeEach((to) => {
  const token = localStorage.getItem('token')
  if (to.path !== '/login' && !token) return '/login'
  if (to.path === '/login' && token) return '/devices'
  return true
})

export default router
