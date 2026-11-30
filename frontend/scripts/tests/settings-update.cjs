/**
 * 回归测试：设置页的「版本与更新」。
 *
 * 只起一个静态文件服务（前端已构建产物），后端接口和主进程 IPC 全用桩，
 * 因此不依赖 Spring Boot、不联网、不真的检查 GitHub。
 *
 * 断言：
 *   1. 版本号来自 app:info，显示成 v0.1.5
 *   2. 点「检查更新」时按钮变「检查中…」且禁用，结果回来后恢复
 *   3. 一次点击只发一次 IPC
 *   4. latest / available / disabled / error 四种结果各自的文案与颜色类
 *   5. 浏览器形态（没有 electronAPI）按钮置灰且给出说明
 *
 * 前置：frontend 下执行过 npx vite build
 * 运行：npm run test:update
 */
const { app, BrowserWindow } = require('electron')
const http = require('node:http')
const fs = require('node:fs')
const path = require('node:path')

// 前端产物落在仓库根的 src/main/resources/static（由 Spring Boot 托管），
// 所以从 frontend/scripts/tests 往上三级才是仓库根
const ROOT = path.resolve(__dirname, '..', '..', '..', 'src', 'main', 'resources', 'static')
const STUB = path.join(__dirname, 'settings-update-stub.cjs')
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.png': 'image/png',
  '.svg': 'image/svg+xml',
  '.ico': 'image/x-icon',
  '.woff2': 'font/woff2'
}

/** SPA 静态服务：命中文件就返回，其余一律回 index.html（和 Spring Boot 的行为一致） */
function serve() {
  return new Promise((resolve) => {
    const server = http.createServer((req, res) => {
      const clean = decodeURIComponent(req.url.split('?')[0])
      let file = path.join(ROOT, clean)
      if (!file.startsWith(ROOT) || !fs.existsSync(file) || fs.statSync(file).isDirectory()) {
        file = path.join(ROOT, 'index.html')
      }
      res.writeHead(200, { 'Content-Type': MIME[path.extname(file)] || 'application/octet-stream' })
      const stream = fs.createReadStream(file)
      stream.on('error', () => res.end())
      stream.pipe(res)
    })
    // 关窗口时客户端会先断，别让这些 socket 错误打断后续用例
    server.on('clientError', (_err, socket) => socket.destroy())
    server.listen(0, '127.0.0.1', () => resolve(server))
  })
}

setTimeout(() => { console.log('FAIL  测试超时'); app.exit(3) }, 120000)

app.whenReady().then(async () => {
  if (!fs.existsSync(path.join(ROOT, 'index.html'))) {
    console.log('FAIL  找不到前端产物，请先在 frontend 下执行 npx vite build')
    app.exit(4)
    return
  }

  const server = await serve()
  const base = `http://127.0.0.1:${server.address().port}`
  const results = []
  const check = (name, ok, detail) => {
    results.push(ok)
    console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${detail ? '  (' + detail + ')' : ''}`)
  }

  // 更新模块自身：开发态必须给出 disabled 说明，main.cjs 靠它决定按钮能否点
  const { setupAutoUpdate } = require(path.join(__dirname, '..', '..', 'electron', 'updater.cjs'))
  const updateLogs = []
  const api = setupAutoUpdate({ log: (m) => updateLogs.push(m), beforeInstall: () => {} })
  const devResult = await api.check()
  check('开发态 updater 标记为 disabled',
    devResult.status === 'disabled' && !!api.disabled, JSON.stringify(devResult))
  check('开发态不加载 electron-updater', updateLogs.some((l) => l.includes('开发模式')), updateLogs[0])

  async function open(extraArgs, offscreen = true) {
    const win = new BrowserWindow({
      width: 1280,
      height: 900,
      show: false,
      webPreferences: {
        // 只读 DOM 的用例不需要 offscreen；离屏窗口开第二个时偶发 ERR_FAILED(-2)
        offscreen,
        contextIsolation: false, // 桩要改页面自己的 window
        preload: STUB,
        additionalArguments: extraArgs || []
      }
    })
    await win.loadURL(base + '/#/settings')
    await sleep(1500)
    return win
  }

  // ---- 桌面形态 ----
  const win = await open()
  const js = (code) => win.webContents.executeJavaScript(code)

  const initial = await js(`(() => {
    const btn = document.querySelector('.update-row button')
    return {
      version: (document.querySelector('.card:last-child .tag') || {}).textContent || '',
      label: btn ? btn.textContent.trim() : '',
      disabled: btn ? btn.disabled : null,
      hint: (document.querySelector('.update-row .desc') || {}).textContent || ''
    }
  })()`)
  check('版本号来自 app:info', initial.version.trim() === '当前 v0.1.5', initial.version.trim())
  check('按钮初始可用文案为「检查更新」', initial.label === '检查更新' && initial.disabled === false,
    `${initial.label} / disabled=${initial.disabled}`)
  check('桌面形态不显示「不支持」提示', !initial.hint.includes('网页版'), initial.hint)

  // 卡住一次检查，观察「检查中…」
  await js(`window.__mode('pending')`)
  await js(`document.querySelector('.update-row button').click()`)
  await sleep(250)
  const busy = await js(`(() => {
    const btn = document.querySelector('.update-row button')
    return { label: btn.textContent.trim(), disabled: btn.disabled, calls: window.__calls }
  })()`)
  check('检查中按钮变成「检查中…」且禁用', busy.label === '检查中…' && busy.disabled === true,
    `${busy.label} / disabled=${busy.disabled}`)
  check('一次点击只发一次 IPC', busy.calls === 1, String(busy.calls))

  await js(`window.__release()`)
  await sleep(300)
  const latest = await js(`(() => {
    const btn = document.querySelector('.update-row button')
    const r = document.querySelector('.update-result')
    return {
      label: btn.textContent.trim(),
      disabled: btn.disabled,
      text: r ? r.textContent.trim() : '',
      cls: r ? r.className : ''
    }
  })()`)
  check('已是最新：文案带当前版本', latest.text.includes('已经是最新版本 0.1.5'), latest.text)
  check('已是最新：用 ok 配色', latest.cls.includes('ok'), latest.cls)
  check('检查结束后按钮恢复', latest.label === '检查更新' && latest.disabled === false,
    `${latest.label} / disabled=${latest.disabled}`)

  const cases = [
    ['available', '发现新版本 0.1.6', 'ok'],
    ['disabled', '开发模式', 'warn'],
    ['error', 'ERR_CONNECTION_RESET', 'err'],
    ['timeout', '检查超时', 'err']
  ]
  for (const [mode, expect, kind] of cases) {
    await js(`window.__mode('${mode}')`)
    await js(`document.querySelector('.update-row button').click()`)
    await sleep(300)
    const got = await js(`(() => {
      const r = document.querySelector('.update-result')
      return { text: r ? r.textContent.trim() : '', cls: r ? r.className : '' }
    })()`)
    check(`${mode} 结果文案`, got.text.includes(expect), got.text)
    check(`${mode} 结果配色为 ${kind}`, got.cls.includes(kind), got.cls)
  }

  // 错误文案要能被用户看懂，且带上原因
  const errText = await js(`document.querySelector('.update-result').textContent.trim()`)
  check('失败原因原样透出（不是只转圈）', errText.startsWith('检查失败：'), errText)

  // ---- 浏览器形态（没有 electronAPI）----
  // 注意顺序：先建新窗口，最后再销毁旧窗口。先 destroy 会让 Chromium 重建网络服务，
  // 紧接着的 loadURL 会随机 ERR_FAILED(-2)，属于测试顺序问题，与用例无关。
  const plain = await open(['--no-api'], false)
  const noApi = await plain.webContents.executeJavaScript(`(() => {
    const btn = document.querySelector('.update-row button')
    return {
      disabled: btn ? btn.disabled : null,
      hint: (document.querySelector('.update-row .desc') || {}).textContent || ''
    }
  })()`)
  check('没有 electronAPI 时按钮禁用', noApi.disabled === true, `disabled=${noApi.disabled}`)
  check('没有 electronAPI 时说明原因', noApi.hint.includes('网页版不支持'), noApi.hint)
  plain.destroy()
  win.destroy()

  const okCount = results.filter(Boolean).length
  console.log(`\n结果：${okCount}/${results.length} 通过`)
  server.close()
  app.exit(okCount === results.length ? 0 : 1)
}).catch((e) => {
  console.log('脚本异常:', e && e.stack)
  app.exit(2)
})
