import { reactive } from 'vue'
import { createSession, chatStream } from '@/api'
import { sessionFor, rememberSession, forgetSession } from './chatSessions'

/**
 * 对话运行时状态：每个分类一份，存在模块作用域，不挂在组件上。
 *
 * 为什么不能放 ChatView 里：
 *   流式回答的生命周期比组件长。原来 messages / streaming / abort 都是组件内的 ref，
 *   一旦离开页面，有两个动作会把回答掐断——
 *   ① ChatView 里 watch(categoryId) 监听的是 route.query，离开页面时 categoryId
 *      从「5」变成 null，watcher 在组件卸载前就执行，里面第一行 `if (streaming) stop()`
 *      直接 abort() 掉 SSE 连接，后端 SseStreamSink 随之停止推帧；
 *   ② 同一函数紧接着 messages.value = []，把已经收到的半截回答也清掉了。
 *   状态搬到模块级后，请求与组件生命周期解绑：离开页面照常收 token，回到页面
 *   接着看同一份 messages，不需要重新问一遍。
 *
 * 键 = categoryId（无分类时用 __default__），与 chatSessions 的会话绑定同构。
 */

export const NODE_LABEL = {
  clarify: '理解问题',
  schema_retrieve: '查找可用数据',
  sql_generate: '生成查询',
  sql_guard: '安全检查',
  sql_execute: '取数',
  judge: '核对结果',
  summarize: '整理回答',
  react: '思考中'
}

const runtimes = new Map()

function keyOf(categoryId) {
  return categoryId == null || categoryId === '' ? '__default__' : String(categoryId)
}

/** 取（或首次创建）某个分类的运行时状态 */
export function runtimeFor(categoryId) {
  const key = keyOf(categoryId)
  let rt = runtimes.get(key)
  if (!rt) {
    // 用 reactive 而不是 ref：模板直接绑 rt.messages / rt.streaming，
    // token 追加时组件重渲染，离开页面期间也不会有人取消它
    rt = reactive({
      sessionId: null,
      messages: [],
      streaming: false,
      abort: null,
      /**
       * 内存里的这份数据是否已可信。
       * false = 还没跟后端对齐过，进页面要拉历史；
       * true  = 已经拉过历史或本轮已发过问，不要再拿历史覆盖（否则会冲掉正在流的回答）。
       */
      loaded: false
    })
    runtimes.set(key, rt)
  }
  return rt
}

/** 客户端已知的会话：内存优先，其次 localStorage 里记的绑定 */
export function bindSession(rt, categoryId) {
  if (!rt.sessionId) rt.sessionId = sessionFor(categoryId)
  return rt.sessionId
}

/**
 * 发一轮提问。返回 false 表示上一轮还在流，直接忽略。
 * onToast 用于把后端错误冒泡到全局提示；组件已经卸载时也能正常弹。
 */
export async function sendMessage(rt, categoryId, text, { onToast } = {}) {
  if (rt.streaming) return false
  // 一轮问答共用同一个时间戳：气泡下面显示的是「这轮什么时候问的」
  const at = Date.now()
  rt.messages.push({ role: 'user', text, trace: [], at })
  rt.messages.push({ role: 'bot', text: '', trace: [], at })
  // 取回响应式代理：直接改 push 进去的原始对象不会触发重渲染
  const botMsg = rt.messages[rt.messages.length - 1]
  rt.streaming = true
  // 从这一刻起内存数据优先，回到页面不再拉历史覆盖
  rt.loaded = true

  try {
    if (!rt.sessionId) {
      rt.sessionId = await createSession(categoryId)
      rememberSession(categoryId, rt.sessionId)
    }
    rt.abort = chatStream(text, rt.sessionId, {
      onToken(t) {
        botMsg.text += t
      },
      onNode(node) {
        const label = NODE_LABEL[node] || '处理中'
        if (botMsg.trace[botMsg.trace.length - 1] !== label) botMsg.trace.push(label)
      },
      onDone() {
        rt.streaming = false
        rt.abort = null
      },
      onError(message) {
        rt.streaming = false
        rt.abort = null
        if (!botMsg.text) botMsg.text = '本次没有生成回答：' + message
        if (onToast) onToast(message)
      }
    })
  } catch (e) {
    rt.streaming = false
    rt.abort = null
    botMsg.text = '无法发起提问：' + e.message
  }
  return true
}

/** 用户主动停止：只有这条路径会 abort 连接 */
export function stopStream(rt) {
  if (rt.abort) {
    rt.abort()
    rt.abort = null
  }
  rt.streaming = false
}

/** 清空当前分类：停流、清消息、解绑会话 */
export function resetRuntime(categoryId, rt) {
  stopStream(rt)
  rt.messages = []
  rt.sessionId = null
  rt.loaded = true
  forgetSession(categoryId)
}
