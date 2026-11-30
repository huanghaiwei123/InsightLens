/**
 * 回归测试：对话里的 markdown 渲染与外链点击。
 *
 * preload 里塞固定历史（见 markdown-stub.cjs），不依赖数据库、不调模型。
 * 断言五件事：
 *   1. 加粗/代码块/表格/链接被渲染，气泡里不再露出 ** 原文
 *   2. 用户自己打的星号保持原样（只有回答走 markdown）
 *   3. 模型输出里的 <script> 与 onerror 被净化
 *   4. 点链接交给系统浏览器（openExternal），不在应用内跳转
 *   5. 裸 URL 也能被识别成链接
 *
 * 前置：后端跑在 8080（或通过 IL_BASE 指定），且已构建过前端产物
 * 运行：npm run test:md
 */
const { app, BrowserWindow } = require('electron')
const path = require('path')

const BASE = process.env.IL_BASE || 'http://127.0.0.1:8080'
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

setTimeout(() => { console.log('FAIL  测试超时'); app.exit(3) }, 90000)

app.whenReady().then(async () => {
  const win = new BrowserWindow({
    width: 1280, height: 900, show: false,
    webPreferences: {
      offscreen: true,
      // 桩要改页面自己的 window.fetch，所以关掉隔离（仅测试窗口）
      contextIsolation: false,
      preload: path.join(__dirname, 'markdown-stub.cjs')
    }
  })
  const js = (code) => win.webContents.executeJavaScript(code)
  const results = []
  const check = (name, ok, detail) => {
    results.push(ok)
    console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${detail ? '  (' + detail + ')' : ''}`)
  }

  await win.loadURL(BASE + '/#/chat?categoryId=1&categoryName=%E6%B5%8B%E8%AF%95')
  await sleep(2500)

  const info = await js(`(() => {
    const bot = document.querySelector('.msg.bot .bubble')
    const user = document.querySelector('.msg.user .bubble')
    return {
      botText: bot ? bot.innerText : '',
      userText: user ? user.innerText : '',
      userHTML: user ? user.innerHTML : '',
      strongs: bot ? [...bot.querySelectorAll('strong')].map(e => e.textContent) : [],
      code: bot && bot.querySelector('pre code') ? bot.querySelector('pre code').textContent : '',
      tableCols: bot ? bot.querySelectorAll('th').length : 0,
      links: bot ? [...bot.querySelectorAll('a')].map(a => ({ href: a.getAttribute('href'), target: a.getAttribute('target') })) : [],
      xss: window.__xss === undefined ? 'none' : String(window.__xss)
    }
  })()`)

  check('加粗渲染成 strong', info.strongs.includes('先补操作系统'), JSON.stringify(info.strongs))
  check('中文冒号后紧跟数字的加粗仍生效',
    info.strongs.includes('数据量：') && info.strongs.includes('字段：') && info.strongs.includes('结论：'),
    JSON.stringify(info.strongs))
  check('气泡里不再出现 ** 原文', !info.botText.includes('**'), info.botText.slice(0, 24))
  check('SQL 代码块保留原文', info.code.includes('SELECT month'), info.code.slice(0, 20))
  check('表格渲染出表头', info.tableCols === 2, info.tableCols + ' 列')
  check('markdown 链接带 target',
    info.links.some((l) => l.href === 'https://www.icourse163.org/' && l.target === '_blank'),
    info.links.length + ' 个链接')
  check('裸链接被自动识别', info.links.some((l) => l.href.indexOf('example.com/path') !== -1))
  check('脚本与事件属性被净化', info.xss === 'none', 'window.__xss=' + info.xss)
  check('用户消息保持纯文本', info.userText.includes('**') && !info.userHTML.includes('<strong>'),
    info.userText.slice(0, 20))

  const clicked = await js(`(() => {
    document.querySelector('.msg.bot .bubble a').click()
    return { opened: window.__opened, hash: location.hash }
  })()`)
  check('点击交给系统浏览器', clicked.opened === 'https://www.icourse163.org/', String(clicked.opened))
  check('没有在应用内跳转', clicked.hash.indexOf('/chat') !== -1, clicked.hash)

  const okCount = results.filter(Boolean).length
  console.log(`\n结果：${okCount}/${results.length} 通过`)
  app.exit(okCount === results.length ? 0 : 1)
}).catch((e) => {
  console.log('脚本异常:', e && e.stack)
  app.exit(2)
})
