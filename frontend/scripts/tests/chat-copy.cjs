/**
 * 回归测试：对话气泡下方的「时间 + 复制」。
 *
 * 用真实后端与库里已有的历史消息（只读，不调模型、不花额度）。
 * 会话 id 不写死：从 1 往上探，取第一条有 ≥2 条消息的会话；
 * 库里一条历史都没有时直接跳过，不误报失败。
 *
 * 前置：后端跑在 8080（或通过 IL_BASE 指定），且已构建过前端产物
 *   java -jar target/InsightLens-0.0.1-SNAPSHOT.jar --server.port=8080
 * 运行：
 *   npm run test:copy            （Windows 上若继承了 ELECTRON_RUN_AS_NODE 要先清掉）
 */
const { app, BrowserWindow, clipboard } = require('electron')

const BASE = process.env.IL_BASE || 'http://127.0.0.1:8080'
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

/** 找一条有内容的会话，返回 sessionId；没有返回 null */
async function probeSession() {
  for (let id = 1; id <= 60; id++) {
    try {
      const res = await fetch(BASE + '/personal/history?sessionId=' + id)
      const body = await res.json()
      if (Array.isArray(body.data) && body.data.length >= 2) return id
    } catch (e) {
      return null
    }
  }
  return null
}

setTimeout(() => { console.log('FAIL  测试超时'); app.exit(3) }, 90000)

app.whenReady().then(async () => {
  const sessionId = await probeSession()
  if (!sessionId) {
    console.log('SKIP  库里没有可用的历史消息，跳过（先随便问一轮再看）')
    app.exit(0)
    return
  }
  console.log('使用会话 sessionId=' + sessionId)

  const win = new BrowserWindow({ width: 1280, height: 900, show: false, webPreferences: { offscreen: true } })
  const js = (code) => win.webContents.executeJavaScript(code)
  const results = []
  const check = (name, ok, detail) => {
    results.push(ok)
    console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${detail ? '  (' + detail + ')' : ''}`)
  }

  console.log('step 1: 绑定一个临时分类到该会话，再进对话页')
  await win.loadURL(BASE + '/#/overview')
  await sleep(800)
  // 999 只是测试用的分类位，不碰用户自己的映射
  await js(`localStorage.setItem('insightlens.chat.sessions', JSON.stringify({ '999': ${sessionId} })); 1`)
  await win.loadURL(BASE + '/#/chat?categoryId=999&categoryName=%E5%A4%8D%E5%88%B6%E9%AA%8C%E8%AF%81')
  await sleep(2500)

  const metas = await js(`[...document.querySelectorAll('.msg')].map(m => ({
    role: m.classList.contains('user') ? 'user' : 'bot',
    time: (m.querySelector('.msg-time') || {}).textContent || '',
    hasCopy: !!m.querySelector('.msg-copy'),
    text: (m.querySelector('.bubble') || {}).innerText || ''
  }))`)
  check('历史消息渲染', metas.length >= 2, metas.length + ' 条')
  check('每条消息都有复制按钮', metas.length > 0 && metas.every((m) => m.hasCopy),
    metas.map((m) => m.role + (m.hasCopy ? '✓' : '✗')).join(' '))
  check('时间显示为 HH:mm', metas.length > 0 && metas.every((m) => /^\d{2}:\d{2}$/.test(m.time.trim())),
    metas.map((m) => m.time).join(' | '))

  console.log('step 2: 替换 clipboard.writeText，检查复制的内容')
  await js(`(() => {
    window.__copied = null
    window.__origWrite = navigator.clipboard.writeText.bind(navigator.clipboard)
    navigator.clipboard.writeText = (t) => { window.__copied = t; return Promise.resolve() }
  })(); 1`)

  const botText = await js(`(() => {
    const m = [...document.querySelectorAll('.msg.bot')].pop()
    m.querySelector('.msg-copy').click()
    return m.querySelector('.bubble').innerText
  })()`)
  await sleep(300)
  const copied = await js('window.__copied')
  check('复制的是 bot 回答正文', copied === botText, '长度 ' + (copied ? copied.length : 0))

  const tick = await js(`(() => {
    const b = [...document.querySelectorAll('.msg.bot')].pop().querySelector('.msg-copy')
    return { copied: b.classList.contains('copied'), title: b.getAttribute('title') }
  })()`)
  check('点击后变为已复制', tick.copied && tick.title === '已复制', 'title=' + tick.title)

  await sleep(1600)
  const back = await js(`(() => {
    const b = [...document.querySelectorAll('.msg.bot')].pop().querySelector('.msg-copy')
    return { copied: b.classList.contains('copied'), title: b.getAttribute('title') }
  })()`)
  check('1.4 秒后恢复复制图标', !back.copied && back.title === '复制这条消息', 'title=' + back.title)

  console.log('step 3: 真实点击 + 系统剪贴板')
  // 把 step 2 的桩换回真实实现，否则写不进系统剪贴板
  await js('navigator.clipboard.writeText = window.__origWrite; 1')
  // 消息多的时候列表自己会滚到底，用户那条可能已经滚出可视区，
  // 先滚到中间再取坐标，否则点击会落到别的元素上
  await js(`document.querySelector('.msg.user').scrollIntoView({ block: 'center' }); 1`)
  await sleep(300)
  const rect = await js(`(() => {
    const r = document.querySelector('.msg.user .msg-copy').getBoundingClientRect()
    return { x: Math.round(r.left + r.width / 2), y: Math.round(r.top + r.height / 2) }
  })()`)
  clipboard.writeText('__before__')
  // 离屏窗口默认没焦点，而 Chromium 只在文档有焦点时才允许写剪贴板
  win.focus()
  win.webContents.focus()
  await sleep(200)
  const hit = await js(`(() => {
    const el = document.elementFromPoint(${rect.x}, ${rect.y})
    const btn = el && el.closest ? el.closest('.msg-copy') : null
    return { tag: el ? el.tagName : 'none', onButton: !!btn, focus: document.hasFocus() }
  })()`)
  check('点击位置落在复制按钮上', hit.onButton, JSON.stringify(hit))
  win.webContents.sendInputEvent({ type: 'mouseMove', x: rect.x, y: rect.y })
  win.webContents.sendInputEvent({ type: 'mouseDown', x: rect.x, y: rect.y, button: 'left', clickCount: 1 })
  win.webContents.sendInputEvent({ type: 'mouseUp', x: rect.x, y: rect.y, button: 'left', clickCount: 1 })
  await sleep(700)

  // 系统剪贴板是共享资源，别的进程正在占用时读出来是空的；给它 3 秒重试
  let osText = clipboard.readText()
  let waitMs = 0
  while (!osText && waitMs < 3000) {
    await sleep(200)
    waitMs += 200
    osText = clipboard.readText()
  }
  const userText = await js(`document.querySelector('.msg.user .bubble').innerText`)
  check('系统剪贴板内容与用户消息一致', osText === userText,
    '长度 ' + osText.length + (waitMs ? '，等待 ' + waitMs + 'ms' : ''))

  // 光标停在按钮上时，勾应该仍是 sage 绿，不被 hover 的墨色盖掉
  const iconColor = await js(`getComputedStyle(document.querySelector('.msg.user .msg-copy')).color`)
  check('悬停时已复制仍是绿色', iconColor === 'rgb(111, 154, 126)', iconColor)

  const okCount = results.filter(Boolean).length
  console.log(`\n结果：${okCount}/${results.length} 通过`)
  app.exit(okCount === results.length ? 0 : 1)
}).catch((e) => {
  console.log('脚本异常:', e && e.stack)
  app.exit(2)
})
