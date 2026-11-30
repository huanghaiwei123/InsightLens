/**
 * 测试桩（仅测试窗口使用，contextIsolation=false 才能直接改 window）：
 * - 用假 fetch 顶掉后端接口，设置页不必真有一个跑着的 Spring Boot
 * - 用假 electronAPI 模拟主进程的 app:info / update:check，覆盖四种返回状态
 * - 加 --no-api 启动参数时故意不注入 electronAPI，模拟浏览器形态
 */
const NO_API = process.argv.includes('--no-api')

const CONFIG = { workspaceRoot: 'C:\\Users\\test\\InsightLens' }
const LLM = {
  active: 'deepseek',
  providers: [
    { id: 'openai', label: 'OpenAI', model: 'gpt-4o-mini', baseUrl: 'https://api.openai.com/v1', masked: 'sk-****1234', configured: true, active: false },
    { id: 'deepseek', label: 'DeepSeek', model: 'deepseek-chat', baseUrl: 'https://api.deepseek.com', masked: 'sk-****5678', configured: true, active: true }
  ]
}

function respond(data) {
  return Promise.resolve({
    ok: true,
    status: 200,
    json: () => Promise.resolve({ code: '200', msg: 'ok', data })
  })
}

window.fetch = (url) => {
  const u = String(url)
  if (u.endsWith('/personal/config')) return respond(CONFIG)
  if (u.endsWith('/personal/settings/llm')) return respond(LLM)
  return respond(null)
}

if (!NO_API) {
  let mode = 'latest'
  let gate = null

  const TABLE = {
    latest: { status: 'latest', current: '0.1.5', latest: '0.1.5', message: '已经是最新版本' },
    available: { status: 'available', current: '0.1.5', latest: '0.1.6', message: '发现新版本 0.1.6' },
    downloaded: { status: 'downloaded', current: '0.1.5', latest: '0.1.6', message: '0.1.6 已下载完成' },
    error: { status: 'error', current: '0.1.5', message: '连接被重置，通常是当前网络访问不了 GitHub（ERR_CONNECTION_RESET）' },
    timeout: { status: 'timeout', current: '0.1.5', message: '检查超时（30 秒无响应），当前网络可能无法访问 GitHub' },
    disabled: { status: 'disabled', current: '0.1.5', message: '开发模式（未打包）不检查更新' }
  }

  window.__calls = 0
  window.__mode = (m) => { mode = m }
  // 门闩：卡住一次未完成的检查，用来观察按钮的「检查中…」态
  window.__release = () => { if (gate) { const g = gate; gate = null; g() } }

  window.electronAPI = {
    appInfo: async () => ({ version: '0.1.5', packaged: true, updateDisabled: '' }),
    checkUpdate: () => {
      window.__calls += 1
      if (mode === 'pending') {
        return new Promise((resolve) => { gate = () => resolve(TABLE.latest) })
      }
      return Promise.resolve(TABLE[mode])
    }
  }
}
