<script setup>
import { ref, computed, onMounted, onBeforeUnmount, provide } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { fetchConfig } from '@/api'
import Icon from '@/components/Icon.vue'

const route = useRoute()
const router = useRouter()
const tabs = [
  { path: '/home', label: '概览', icon: 'overview' },
  { path: '/report', label: '数据报表', icon: 'report' },
  { path: '/chat', label: '对话', icon: 'chat' },
  { path: '/upload', label: '上传文件', icon: 'upload' },
  { path: '/settings', label: '设置', icon: 'settings' }
]
const serviceOk = ref(false)
const workspaceRoot = ref('')

// 全局 toast：任意子组件 inject('toast') 后弹提示
const toastMsg = ref('')
let toastTimer = null
function toast(msg) {
  toastMsg.value = msg
  clearTimeout(toastTimer)
  toastTimer = setTimeout(() => { toastMsg.value = '' }, 2600)
}
provide('toast', toast)
provide('workspaceRoot', workspaceRoot)

/**
 * 页面内钻取（分类层级、对话里的会话切换）不产生路由历史，
 * 直接 router.back() 会跳过它们跳到上一个标签页。需要拦截的页面用
 * registerBack 注册回调：返回 true 表示这次已经退了一层，false 交回路由回退。
 */
const backHandlers = ref([])
function registerBack(handler) {
  backHandlers.value.push(handler)
  return () => {
    const i = backHandlers.value.lastIndexOf(handler)
    if (i >= 0) backHandlers.value.splice(i, 1)
  }
}
provide('registerBack', registerBack)

// history.state 不是响应式的，靠 route.fullPath 变化触发重算
const canBack = computed(() => {
  void route.fullPath
  return backHandlers.value.length > 0 || Boolean(window.history.state?.back)
})

function goBack() {
  const handler = backHandlers.value[backHandlers.value.length - 1]
  if (handler && handler() !== false) return
  if (window.history.state?.back) router.back()
}

function goForward() {
  if (window.history.state?.forward) router.forward()
}

function onKeydown(e) {
  if (!e.altKey) return
  if (e.key === 'ArrowLeft') { e.preventDefault(); goBack() }
  else if (e.key === 'ArrowRight') { e.preventDefault(); goForward() }
}

// 鼠标侧键只能由主进程转发（Electron 不把它派发给网页），浏览器形态下为 null
let offNavigate = null

onMounted(() => {
  fetchConfig().then((d) => {
    workspaceRoot.value = d.workspaceRoot || ''
    serviceOk.value = true
  }).catch(() => { serviceOk.value = false })
  window.addEventListener('keydown', onKeydown)
  offNavigate = window.electronAPI?.onNavigate?.(
    (direction) => (direction === 'forward' ? goForward() : goBack())
  )
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  offNavigate?.()
})
</script>

<template>
  <div class="app-shell">
    <header class="kb-topbar kb-scope">
      <div class="kb-brand">
        <span class="kb-brand-mark"><Icon name="logo" :size="16" /></span>
        <div>
          <div class="kb-brand-name">InsightLens</div>
          <span class="kb-brand-sub">Data Q&amp;A</span>
        </div>
      </div>
      <button type="button" class="kb-back" :disabled="!canBack"
              title="返回（鼠标侧键 / Alt+←）" aria-label="返回上一页" @click="goBack">
        <Icon name="back" :size="15" />
      </button>
      <nav class="kb-nav" aria-label="主导航">
        <router-link v-for="t in tabs" :key="t.path" :to="t.path"
                     class="kb-nav-item" :class="{ active: route.path === t.path }">
          <Icon :name="t.icon" :size="14" />
          <span>{{ t.label }}</span>
        </router-link>
      </nav>
      <span class="kb-service">
        <i class="dot" :class="serviceOk ? 'ok' : 'err'"></i>
        {{ serviceOk ? '服务已连接' : '服务未连接' }}
      </span>
    </header>

    <main class="view">
      <router-view />
    </main>

    <div class="toast" :class="{ show: toastMsg }">{{ toastMsg }}</div>
  </div>
</template>
