/**
 * 鼠标侧键 → 页面导航。
 *
 * Electron 不把鼠标侧键派发给网页，只以 `app-command` 的形式送到主进程，
 * 所以必须在这里接。这里只转发意图，退到哪一层由页面决定：
 * 分类页要在钻取层级和路由之间分层回退（见 App.vue 的 goBack）。
 *
 * 单独成文件而不是内联在 createWindow 里，是为了让测试脚本能引用同一份实现。
 */
function wireNavigation(win) {
  win.on('app-command', (_event, command) => {
    if (command === 'browser-backward') win.webContents.send('app:navigate', 'back')
    else if (command === 'browser-forward') win.webContents.send('app:navigate', 'forward')
  })
}

module.exports = { wireNavigation }
