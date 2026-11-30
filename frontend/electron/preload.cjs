const { contextBridge, ipcRenderer } = require('electron')

// 渲染进程只能拿到这两个方法；工作区路径由后端 /personal/config 提供，
// 不需要把 Node 的 app.getPath 暴露给页面。
contextBridge.exposeInMainWorld('electronAPI', {
  openFile: (absPath) => ipcRenderer.invoke('file:open', absPath),
  showItemInFolder: (absPath) => ipcRenderer.invoke('file:show', absPath),
  // 对话里的外链交给系统浏览器打开；浏览器形态没有这个 API，调用方要自己兜底
  openExternal: (url) => ipcRenderer.invoke('shell:openExternal', url),
  // 设置页展示版本号 + 判断更新是否可用（开发态/被环境变量关掉时 disabled 非空）
  appInfo: () => ipcRenderer.invoke('app:info'),
  // 手动检查更新：永远 resolve 成 { status, current, latest, message }，不抛异常
  checkUpdate: () => ipcRenderer.invoke('update:check'),
  // 鼠标侧键由主进程转成导航意图；返回取消订阅函数，组件卸载时要调
  onNavigate: (handler) => {
    const listener = (_event, direction) => handler(direction)
    ipcRenderer.on('app:navigate', listener)
    return () => ipcRenderer.removeListener('app:navigate', listener)
  }
})
