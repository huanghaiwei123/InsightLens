import { Marked } from 'marked'
import DOMPurify from 'dompurify'

/**
 * CommonMark 的加粗闭合要求 `**` 是「右邻接标点」：它前面是标点时必须跟空格或标点。
 * 中文没有词间空格，模型又爱写 `**数据量：**30 行`，闭合 `**` 后面直接跟数字，
 * 于是整对标记不生效，界面上原样露出星号（`**工作表：**「工单」` 反而正常，
 * 因为后面跟的是中文引号）。这里补一条更宽松的规则兜住这种写法。
 *
 * 宽松是有边界的：
 * - 内容首尾不许是空白，`a ** b ** c` 不会被误判成加粗；
 * - 代码块与行内代码里的 `**` 由 marked 自己的 token 先整段吃掉，不会进来；
 * - `***粗斜***` 放给内置规则处理，闭合处多一个 `*` 就不匹配。
 */
const cjkStrong = {
  name: 'cjkStrong',
  level: 'inline',
  start(src) {
    const i = src.indexOf('**')
    return i < 0 ? undefined : i
  },
  tokenizer(src) {
    const m = /^\*\*(?!\s)([\s\S]*?[^\s*])\*\*(?!\*)/.exec(src)
    if (!m) return
    return {
      type: 'cjkStrong',
      raw: m[0],
      text: m[1],
      tokens: this.lexer.inlineTokens(m[1])
    }
  },
  renderer(token) {
    return `<strong>${this.parser.parseInline(token.tokens)}</strong>`
  }
}

/**
 * 用独立实例而不是全局 marked.use()：
 * 全局注册会污染其它可能引入 marked 的地方，实例的配置边界更清楚。
 */
const md = new Marked()
md.use({ gfm: true, breaks: true }) // 表格、裸链接自动识别；单个换行即换行，问答里更符合直觉
md.use({ extensions: [cjkStrong] })

/**
 * 只做 markdown → HTML，不碰 DOM。
 * 单独导出是为了能在 node 里跑回归（批量校验历史回答有没有漏解析的标记），
 * 净化那一步依赖 DOM，放不进来。
 */
export function parseMarkdown(text) {
  return md.parse(text || '')
}

export function renderMarkdown(text) {
  const html = DOMPurify.sanitize(parseMarkdown(text), {
    // 对话里不需要表单与外部资源：img 会发起远程请求，直接把阅读记录漏出去
    FORBID_TAGS: ['style', 'form', 'input', 'iframe', 'img', 'video', 'audio'],
    FORBID_ATTR: ['style']
  })

  // 链接统一补 target/rel：点击由 ChatView 的事件代理转给系统浏览器，
  // 这里补属性是为了右键「在新窗口打开」时也不至于开出一个裸 Electron 窗口
  const doc = new DOMParser().parseFromString(html, 'text/html')
  doc.querySelectorAll('a[href]').forEach((a) => {
    a.setAttribute('target', '_blank')
    a.setAttribute('rel', 'noopener noreferrer')
  })
  return doc.body.innerHTML
}
