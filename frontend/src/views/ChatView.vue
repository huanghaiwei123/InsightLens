<script setup>
import { ref, computed, inject, nextTick, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { fetchHistory } from '@/api'
import { runtimeFor, bindSession, sendMessage, stopStream, resetRuntime } from '@/store/chatRuntime'

const toast = inject('toast')
const route = useRoute()
const router = useRouter()

const categoryId = computed(() => route.query.categoryId || null)
const categoryName = computed(() => route.query.categoryName || '通用对话')

/**
 * 对话状态来自模块级运行时（见 store/chatRuntime.js），不放在本组件里：
 * 离开页面时组件卸载，但流式请求和已收到的内容要继续存在，
 * 这样切到报表再回来，回答还在，甚至还在继续往下出。
 */
const runtime = computed(() => runtimeFor(categoryId.value))
const input = ref('')
const historyLoading = ref(false)
const listEl = ref(null)

/**
 * 首次进入（或换到另一个分类）时按需拉历史。
 * 三种情况直接跳过：
 * - 不在对话路由上：这是离开页面触发的 watcher，不能动任何状态；
 * - 内存里已有数据（loaded）：拉历史会冲掉正在流式追加的回答；
 * - 该分类还没绑定过会话：没有历史可拉。
 */
async function ensureHistory() {
  if (route.path !== '/chat') return
  const rt = runtime.value
  if (rt.loaded) return
  const sessionId = bindSession(rt, categoryId.value)
  if (!sessionId) {
    rt.loaded = true
    return
  }
  historyLoading.value = true
  try {
    const rows = (await fetchHistory(sessionId)) || []
    // 拉取期间可能已经切到别的分类，别把结果写到当前视图上
    if (runtime.value !== rt) return
    rt.messages = rows.map((r) => ({
      role: r.role === 'user' ? 'user' : 'bot',
      text: r.text || '',
      trace: []
    }))
    rt.loaded = true
    scrollBottom()
  } catch (e) {
    toast('历史加载失败：' + e.message)
  } finally {
    historyLoading.value = false
  }
}

watch(() => [route.path, categoryId.value], ensureHistory, { immediate: true })

async function send() {
  const text = input.value.trim()
  const rt = runtime.value
  if (!text || rt.streaming) return
  input.value = ''
  scrollBottom()
  await sendMessage(rt, categoryId.value, text, { onToast: toast })
}

function stop() {
  stopStream(runtime.value)
}

function clear() {
  resetRuntime(categoryId.value, runtime.value)
  toast('已清空当前分类的对话')
}

function backToCategories() {
  router.push('/report')
}

function scrollBottom() {
  nextTick(() => { if (listEl.value) listEl.value.scrollTop = listEl.value.scrollHeight })
}

// 回答在后台继续追加时也要跟到底部；用最后一个气泡的长度做信号，比整个数组浅
watch(
  () => {
    const list = runtime.value.messages
    const last = list[list.length - 1]
    return list.length + (last ? last.text.length : 0)
  },
  scrollBottom
)
</script>

<template>
  <div class="wrap chat-page">
    <div class="page-head">
      <button type="button" class="btn ghost chat-back" @click="backToCategories">← 返回分类</button>
      <div class="kicker">Chat · {{ categoryName }}</div>
      <h1>和「{{ categoryName }}」对话</h1>
      <p>这个分类有独立的对话与检索范围。切到别的页面再回来，回答不会中断，也不会丢。</p>
    </div>

    <div class="card">
      <div class="chat-layout">
        <div class="msg-list" ref="listEl">
          <div v-if="historyLoading" class="empty">正在恢复这段对话…</div>
          <div v-else-if="!runtime.messages.length" class="empty">
            <div class="big">✦</div>
            <div>还没有开始对话</div>
            <div class="small" style="margin-top:8px">试试问：「这个分类里有哪些数据？」</div>
          </div>
          <div v-for="(m, i) in runtime.messages" :key="i" class="msg" :class="m.role">
            <div class="avatar">{{ m.role === 'user' ? '我' : '◈' }}</div>
            <div>
              <div class="bubble">{{ m.text || (runtime.streaming && m.role === 'bot' ? '正在思考…' : '') }}</div>
              <div v-if="m.trace.length" class="trace-line">经过：{{ m.trace.join(' → ') }}</div>
            </div>
          </div>
        </div>

        <div class="composer">
          <textarea v-model="input" placeholder="输入你的问题，回车发送，Shift+回车换行…"
                    @keydown.enter.exact.prevent="send" :disabled="runtime.streaming"></textarea>
          <button v-if="runtime.streaming" class="btn ghost" @click="stop">停止</button>
          <button v-else class="btn primary" @click="send" :disabled="!input.trim()">发送</button>
          <button class="btn ghost" @click="clear" title="清空当前分类的对话">清空</button>
        </div>
        <div class="small muted">单次回答最长等待约 2 分钟。离开页面不影响生成，历史保存在本机，清空后无法恢复。</div>
      </div>
    </div>
  </div>
</template>
