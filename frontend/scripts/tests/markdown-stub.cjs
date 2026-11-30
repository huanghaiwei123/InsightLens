/**
 * 测试窗口专用 preload（contextIsolation:false）：
 * 页面加载前改掉 localStorage 与 fetch，让对话页直接渲染固定内容。
 * 不碰真实会话、不调模型。
 */
const ROWS = [
  { role: 'user', text: '请给点建议，**这是我打的星号**', createdAt: '2026-11-30T10:00:00' },
  {
    role: 'assistant',
    text: [
      '# 训练建议',
      '',
      '**先补操作系统**，再看 `数据库原理`。',
      '',
      '```sql',
      'SELECT month, SUM(gmv) FROM orders GROUP BY 1',
      '```',
      '',
      '- 第一条建议',
      '- 第二条建议',
      '',
      // 中文没有词间空格，模型爱这么写：闭合 ** 后面直接跟数字/文字，
      // 标准 CommonMark 认为这不算合法闭合，会原样露出星号
      '- **数据量：**30 行',
      '- **字段：**工单号、来源渠道',
      '**结论：**建议先补基础课',
      '',
      '| 月份 | GMV |',
      '| --- | --- |',
      '| 1 月 | 1200 |',
      '',
      '参考：[中国大学MOOC](https://www.icourse163.org/)',
      '',
      '裸链接 https://example.com/path?q=1',
      '',
      // 拆开写，避免这段源码本身被执行或被打包器误认
      '<script>window.__xss = 1</scr' + 'ipt>',
      '<img src=x onerror="window.__xss=2">'
    ].join('\n'),
    createdAt: '2026-11-30T10:01:00'
  }
]

localStorage.setItem('insightlens.chat.sessions', JSON.stringify({ '1': 1 }))
window.__opened = null
// 浏览器形态没有这个 API，测试里桩一个，用来断言点击走的是系统浏览器
window.electronAPI = {
  openExternal: (url) => { window.__opened = url; return Promise.resolve('') }
}

const orig = window.fetch
window.fetch = function (url, opts) {
  const u = String(url)
  if (u.indexOf('/personal/history') !== -1) {
    return Promise.resolve(new Response(JSON.stringify({ code: '200', msg: 'ok', data: ROWS }),
      { headers: { 'Content-Type': 'application/json' } }))
  }
  return orig(url, opts)
}
