/**
 * 把本机已安装的 DuckDB excel 扩展复制进前端构建产物，随安装包一起分发。
 *
 * 背景：后端启动要执行 LOAD excel，DuckDB 对显式 LOAD 不会联网下载（实测扩展目录为空时
 * 直接报 not found）。用户机器上没装过扩展，后端就起不来；也不能假设用户有网。
 * 所以打包时把扩展带上，由后端在启动时复制到 ~/.duckdb/extensions/<版本>/<平台>/。
 *
 * 来源优先级：本机 ~/.duckdb 里已装的那份。没有就先跑一次后端（会 INSTALL），或手动
 * 执行 `INSTALL excel`，再重新打包。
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

const missing = FILES.filter((f) => !fs.existsSync(path.join(srcDir, f)))
if (missing.includes(FILES[0])) {
  console.error(
    `[duckdb-ext] 本机缺少 excel 扩展：${path.join(srcDir, FILES[0])}\n` +
      '先启动一次后端让它 INSTALL，或执行 `INSTALL excel`，再重新打包。'
  )
  process.exit(1)
}

fs.mkdirSync(out, { recursive: true })
for (const f of FILES) {
  if (!fs.existsSync(path.join(srcDir, f))) continue
  fs.copyFileSync(path.join(srcDir, f), path.join(out, f))
}

const size = fs.statSync(path.join(out, FILES[0])).size
console.log(`[duckdb-ext] 已复制 ${FILES[0]} (${(size / 1024 / 1024).toFixed(1)} MB) -> ${out}`)
