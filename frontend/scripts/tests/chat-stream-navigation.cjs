/**
 * 回归测试：离开对话页不应中断流式回答。
 *
 * 不碰 CDP，改用页面内覆盖 window.fetch（api 层是在调用时才取全局 fetch，
 * 页面加载后再替换依然生效），把 /personal/chat/stream 换成本地 ReadableStream：
 * 每 300ms 吐一个 token，共 12 个。全程不发真实请求，不消耗模型额度。
 *
 * 前置：需要后端在 8099 端口跑着（只用来托管页面，不参与断言）
 *   java -jar target/InsightLens-0.0.1-SNAPSHOT.jar --server.port=8099
 * 运行：
 *   npm run test:chat            （Windows 上若继承了 ELECTRON_RUN_AS_NODE 要先清掉）
 */
const { app, BrowserWindow } = require('electron')

const URL_BASE = 'http://127.0.0.1:8099'
const CHAT = '/#/chat?categoryId=1&categoryName=%E6%B5%8B%E8%AF%95%E5%88%86%E7%B1%BB'
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

const STUB = `(() => {
  const orig = window.fetch
  window.__il = { tokens: 0, aborted: 0 }
  window.fetch = function (url, opts) {
    opts = opts || {}
    const u = String(url)
    if (u.indexOf('/personal/create') !== -1) {
      return Promise.resolve(new Response(JSON.stringify({ code: '200', msg: 'ok', data: 99 }),
        { headers: { 'Content-Type': 'application/json' } }))
    }
    if (u.indexOf('/personal/history') !== -1) {
      return Promise.resolve(new Response(JSON.stringify({ code: '200', msg: 'ok', data: [] }),
        { headers: { 'Content-Type': 'application/json' } }))
    }
    if (u.indexOf('/personal/chat/stream') !== -1) {
      const enc = new TextEncoder()
      const body = new ReadableStream({
        start(c) {
          let i = 0
          const timer = setInterval(function () {
            i += 1
            c.enqueue(enc.encode('event: token\\ndata: ' + JSON.stringify({ type: 'token', text: '片段' + i + '。' }) + '\\n\\n'))
            window.__il.tokens = i
            if (i >= 12) {
              clearInterval(timer)
              c.enqueue(enc.encode('event: done\\ndata: {"type":"done"}\\n\\n'))
              c.close()
            }
          }, 300)
          if (opts.signal) {
            opts.signal.addEventListener('abort', function () {
              window.__il.aborted += 1
              clearInterval(timer)
              try { c.close() } catch (e) {}
            })
          }
        }
      })
      return Promise.resolve(new Response(body, { headers: { 'Content-Type': 'text/event-stream' } }))
    }
    return orig(url, opts)
  }
})()`

// 兜底：任何一步卡住都在 60 秒后带着失败退出，不留悬挂进程
setTimeout(() => {
  console.log('FAIL  测试超时，未走到断言')
  app.exit(3)
}, 60000)

app.whenReady().then(async () => {
  const win = new BrowserWindow({ width: 1400, height: 900, show: false, webPreferences: { offscreen: true } })
  const js = (code) => win.webContents.executeJavaScript(code)

  console.log('step 1: 加载对话页')
  await win.loadURL(URL_BASE + CHAT)
  await sleep(2500)

  console.log('step 2: 安装 fetch 桩')
  const stubbed = await js(STUB + '; typeof window.__il')
  console.log('  桩状态:', stubbed)

  const results = []
  const check = (name, ok, detail) => {
    results.push({ name, ok })
    console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${detail ? '  (' + detail + ')' : ''}`)
  }

  await js(`(() => {
    const ta = document.querySelector('.composer textarea')
    ta.value = '离线测试问题'
    ta.dispatchEvent(new Event('input', { bubbles: true }))
  })()`)
  // v-model 更新后按钮要等一次渲染才不是 disabled，隔开一拍再点
  await sleep(200)
  const clicked = await js(`(() => {
    const btn = document.querySelector('.composer .btn.primary')
    if (!btn) return 'no-button'
    if (btn.disabled) return 'still-disabled'
    btn.click()
    return 'clicked'
  })()`)
  console.log('  发送按钮:', clicked)
  await sleep(1200)

  const sent = await js(`document.querySelectorAll('.msg.user').length`)
  check('提问已进入消息列表', sent > 0, 'user 气泡 ' + sent + ' 条')

  const before = await js('window.__il.tokens')
  check('发送后开始收 token', before > 0, '已收 ' + before + ' 个')

  console.log('step 3: 流式途中离开页面')
  await js(`location.hash = '#/report'`)
  await sleep(1800)
  const afterLeave = await js('window.__il.tokens')
  check('离开页面后仍在收 token', afterLeave > before, `${before} → ${afterLeave}`)

  await sleep(3000)
  const state = await js('window.__il')
  check('连接未被 abort', state.aborted === 0, 'aborted=' + state.aborted)
  check('离开期间跑完整轮', state.tokens >= 12, 'tokens=' + state.tokens)

  console.log('step 4: 回到对话页')
  await js(`location.hash = ${JSON.stringify(CHAT.slice(1))}`)
  await sleep(1500)
  const lastBubble = await js(`(() => {
    const list = [...document.querySelectorAll('.msg.bot .bubble')]
    return list.length ? list[list.length - 1].innerText : ''
  })()`)
  check('回到对话页回答完整', lastBubble.indexOf('片段12') !== -1, '长度 ' + lastBubble.length)
  check('开头没有被覆盖', lastBubble.indexOf('片段1') === 0, lastBubble.slice(0, 24))

  const failed = results.filter((r) => !r.ok)
  console.log(`\n结果：${results.length - failed.length}/${results.length} 通过`)
  app.exit(failed.length ? 1 : 0)
}).catch((e) => {
  console.log('测试脚本异常:', e && e.message)
  app.exit(2)
})
