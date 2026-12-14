/**
 * 把本机已安装的 DuckDB excel 扩展复制进前端构建产物，随安装包一起分发。
 *
 * 背景：后端启动时会显式 LOAD excel。DuckDB 的自动安装只对「函数被调用时的隐式 autoload」
 * 生效（autoinstall_known_extensions=true 时去扩展仓库拉），显式 LOAD 不会触发下载，
 * 扩展目录为空时直接报 not found。所以启动阶段必须有本地文件，否则应用起不来。
 *
 * 来源：本机 ~/.duckdb 里已装的那份。找不到时**不再中断打包**，只提示并在产物里留空目录——
 * 运行时有 INSTALL excel 兜底，只要用户机器联网就能自己装好；想要离线可用再补这一步。
 */
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

// 与 pom.xml 的 duckdb_jdbc 版本对应；升级驱动时必须同步
const VERSION = 'v2.0.0'
const PLATFORM = 'windows_amd64'
const FILES = ['excel.duckdb_extension', 'excel.duckdb_extension.info']

const here = path.dirname(fileURLToPath(import.meta.url))
const out = path.resolve(here, '..', 'duckdb-ext')
const srcDir = path.join(os.homedir(), '.duckdb', 'extensions', VERSION, PLATFORM)
const srcExt = path.join(srcDir, FILES[0])

fs.mkdirSync(out, { recursive: true })

if (!fs.existsSync(srcExt)) {
  console.warn(
    `\n[duckdb-ext] 提醒：本机未找到 excel 扩展，本次打包将不含内置副本。\n` +
      `  期望位置：${srcExt}\n` +
      `  影响：安装包首次启动会联网执行 INSTALL excel（约 46MB），无网/内网受限的机器会启动失败。\n` +
      `  想让安装包离线可用，先装上扩展再重新打包，二选一：\n` +
      `    1) 启动一次后端（自动 INSTALL），或\n` +
      `    2) 用 DuckDB 执行 "INSTALL excel;"\n` +
      `  完成后重新运行 npm run dist 即可。本次继续打包，不中断。\n`
  )
  process.exit(0)
}

for (const f of FILES) {
  if (!fs.existsSync(path.join(srcDir, f))) continue
  fs.copyFileSync(path.join(srcDir, f), path.join(out, f))
}

const size = fs.statSync(path.join(out, FILES[0])).size
console.log(`[duckdb-ext] 已复制 ${FILES[0]} (${(size / 1024 / 1024).toFixed(1)} MB) -> ${out}`)
