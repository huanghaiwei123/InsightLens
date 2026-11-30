<script setup>
import { ref, computed, inject, nextTick, watch, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { fetchHistory } from '@/api'
import { runtimeFor, bindSession, sendMessage, stopStream, resetRuntime } from '@/store/chatRuntime'
import Icon from '@/components/Icon.vue'
import MarkdownBody from '@/components/MarkdownBody.vue'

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

/** 刚复制过的那条消息下标，1.4 秒后复位；只影响图标，不进对话数据 */
const copiedIndex = ref(-1)
let copiedTimer = null

onBeforeUnmount(() => { if (copiedTimer) clearTimeout(copiedTimer) })

/** 时间只显示到分钟：消息行里再精确没有意义，反而占地方 */
function fmtClock(t) {
  if (!t) return ''
  // 历史是后端给的 "2026-11-30T17:29:12"，本轮是 Date.now() 的数字，两种都吃
  const d = t instanceof Date ? t : new Date(typeof t === 'string' ? t.replace(' ', 'T') : t)
  if (Number.isNaN(d.getTime())) return ''
  return String(d.getHours()).padStart(2, '0') + ':' + String(d.getMinutes()).padStart(2, '0')
}

/**
 * 复制一条消息。
 * 取气泡渲染后的文本而不是消息原文：回答是 markdown，原文带 ** 和 ``` 围栏，
 * 粘到文档或聊天框里就是一堆记号；这里要的是用户看到的那一段。
 * 万一气泡还没渲染出来，退回消息原文。
 */
async function copyMessage(m, i, ev) {
  if (!m.text) return
  const msgEl = ev && ev.currentTarget ? ev.currentTarget.closest('.msg') : null
  const bubble = msgEl ? msgEl.querySelector('.bubble') : null
  const text = (bubble && bubble.innerText.trim()) || m.text
  let ok = false
  try {
    await navigator.clipboard.writeText(text)
    ok = true
  } catch (e) {
    ok = legacyCopy(text)
  }
  if (!ok) {
    toast('复制失败，请手动选中文字')
    return
  }
  copiedIndex.value = i
  if (copiedTimer) clearTimeout(copiedTimer)
  copiedTimer = setTimeout(() => { copiedIndex.value = -1 }, 1400)
}

function legacyCopy(text) {
  const ta = document.createElement('textarea')
  ta.value = text
  ta.setAttribute('readonly', '')
  ta.style.cssText = 'position:fixed;top:0;left:-9999px;opacity:0'
  document.body.appendChild(ta)
  ta.select()
  let ok = false
  try { ok = document.execCommand('copy') } catch (e) { ok = false }
  document.body.removeChild(ta)
  return ok
}

/**
 * 回答里的链接：桌面端交系统浏览器打开，浏览器形态新开标签页。
 * 用事件代理挂在消息列表上，流式追加的内容不需要单独绑定。
 */
function onContentClick(e) {
  const a = e.target.closest && e.target.closest('a[href]')
  if (!a) return
  e.preventDefault()
  const url = a.getAttribute('href') || ''
  // markdown 里可能有相对链接或锚点，这种在本应用里没有落点，直接忽略
  if (!/^https?:\/\//i.test(url)) return
  if (window.electronAPI && window.electronAPI.openExternal) {
    window.electronAPI.openExternal(url)
  } else {
    window.open(url, '_blank', 'noopener,noreferrer')
  }
}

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
      trace: [],
      at: r.createdAt || null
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
        <div class="msg-list" ref="listEl" @click="onContentClick">
          <div v-if="historyLoading" class="empty">正在恢复这段对话…</div>
          <div v-else-if="!runtime.messages.length" class="empty">
            <div class="big">✦</div>
            <div>还没有开始对话</div>
            <div class="small" style="margin-top:8px">试试问：「这个分类里有哪些数据？」</div>
          </div>
          <div v-for="(m, i) in runtime.messages" :key="i" class="msg" :class="m.role">
            <div class="avatar">{{ m.role === 'user' ? '我' : '◈' }}</div>
            <div class="msg-body">
              <div class="bubble">
                <MarkdownBody v-if="m.role === 'bot' && m.text" :text="m.text" />
                <template v-else>{{ m.role === 'user' ? m.text : (runtime.streaming ? '正在思考…' : '') }}</template>
              </div>
              <div v-if="m.trace.length" class="trace-line">经过：{{ m.trace.join(' → ') }}</div>
              <!-- 还没出正文（正在思考）时不占位，出了正文才给时间与复制 -->
              <div v-if="m.text" class="msg-meta">
                <span v-if="fmtClock(m.at)" class="msg-time">{{ fmtClock(m.at) }}</span>
                <button
                  type="button" class="msg-copy"
                  :class="{ copied: copiedIndex === i }"
                  :title="copiedIndex === i ? '已复制' : '复制这条消息'"
                  :aria-label="copiedIndex === i ? '已复制' : '复制这条消息'"
                  @click="copyMessage(m, i, $event)"
                >
                  <Icon :name="copiedIndex === i ? 'check' : 'copy'" :size="13" />
                </button>
              </div>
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
