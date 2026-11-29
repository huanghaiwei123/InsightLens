<script setup>
/**
 * 立体粒子场：真正的三维点云 + 透视投影，不是 CSS 平移堆出来的假立体。
 *
 * 为什么不用 three.js：
 *   1. 只渲染一组点与线，三维管线（WebGL 上下文、着色器、矩阵库）收益不成比例，
 *      而体积会多出 600KB 以上，打进安装包不划算；
 *   2. 2D canvas 有高斯光晕 sprite，用 drawImage 缩放即可，反而比在 WebGL 里
 *      写点精灵着色器更快落地。
 *
 * 关键实现点：
 *   - 点分布在球面上（斐波那契格），七成贴壳、三成内缩，形成体积而不是一层薄片；
 *   - 邻近连线在构建期算好：刚体旋转不改变三维距离，所以每帧只需一次投影；
 *   - 绘制顺序按 z 从远到近，前景粒子自然压住背景粒子；
 *   - 三种降级：系统「减少动画」/ 页面「缩短动画」→ 只画一帧静止画面；
 *     页面「关闭粒子」→ 整个隐藏且不启动渲染循环。
 */
import { onBeforeUnmount, onMounted, ref } from 'vue'

const props = defineProps({
  count: { type: Number, default: 168 },
  /** 每个点最多连出几条线，越小越干净 */
  links: { type: Number, default: 2 },
  /** 自转速度（弧度/毫秒），默认约 90 秒一圈 */
  speed: { type: Number, default: 0.00007 },
  /** 球体半径 = 容器短边 × radius。首屏用 0.4，铺满背景时可放大到 0.6 以上 */
  radius: { type: Number, default: 0.4 },
  /** 整体不透明度。当背景用时要压淡，避免抢内容 */
  dim: { type: Number, default: 1 }
})

const host = ref(null)
const canvasEl = ref(null)

// 取色全部来自 theme.css 的暖色系，但比界面色再深一档：
// 在米白底上做叠加，浅色会被背景漂白成粉雾，深一档才立得住。
const PALETTE = [
  { rgb: '152, 72, 36', weight: 52, size: 1 },    // 深赤陶
  { rgb: '183, 95, 49', weight: 30, size: 1.05 }, // --terra-deep
  { rgb: '146, 108, 50', weight: 12, size: 0.95 },// 深金
  { rgb: '82, 120, 96', weight: 6, size: 0.9 }    // 深鼠尾草
]
const TOTAL_WEIGHT = PALETTE.reduce((s, p) => s + p.weight, 0)

let ctx = null
let W = 0
let H = 0
let cx = 0
let cy = 0
let R = 0
let focal = 0
let dpr = 1

let nodes = []
let order = []
let pairs = []

let raf = 0
let last = 0
let spin = 0
let reveal = 0

let pointerX = 0
let pointerY = 0
let tiltX = 0
let tiltY = 0

let visible = true
let mode = 'run' // run | static | off

const sprites = new Map()

/* ---------------- 光晕贴图：每种颜色只生成一次，逐帧 drawImage 缩放 ---------------- */
function sprite(rgb) {
  if (sprites.has(rgb)) return sprites.get(rgb)
  const S = 64
  const c = document.createElement('canvas')
  c.width = c.height = S
  const g = c.getContext('2d')
  const grd = g.createRadialGradient(S / 2, S / 2, 0, S / 2, S / 2, S / 2)
  grd.addColorStop(0, `rgba(${rgb}, 1)`)
  grd.addColorStop(0.28, `rgba(${rgb}, .85)`)
  grd.addColorStop(0.55, `rgba(${rgb}, .26)`)
  grd.addColorStop(1, `rgba(${rgb}, 0)`)
  g.fillStyle = grd
  g.beginPath()
  g.arc(S / 2, S / 2, S / 2, 0, Math.PI * 2)
  g.fill()
  sprites.set(rgb, c)
  return c
}

function pickColor() {
  let r = Math.random() * TOTAL_WEIGHT
  for (const p of PALETTE) {
    r -= p.weight
    if (r <= 0) return p
  }
  return PALETTE[0]
}

/* ---------------- 建点：斐波那契球面 ---------------- */
function build(n) {
  nodes = []
  order = []
  pairs = []
  const golden = Math.PI * (3 - Math.sqrt(5))

  for (let i = 0; i < n; i++) {
    const y = 1 - (i / Math.max(n - 1, 1)) * 2
    const ring = Math.sqrt(Math.max(0, 1 - y * y))
    const theta = golden * i
    // 七成贴壳、三成内缩：纯球壳看起来像贴图，掺入内层才有纵深
    const rad = i % 10 < 7 ? 0.94 + Math.random() * 0.07 : 0.52 + Math.random() * 0.36
    const color = pickColor()
    // size 分布刻意偏小：少数大点作锚点，多数小点作衬托，才不像随机噪点
    const big = Math.random() < 0.12
    nodes.push({
      x: Math.cos(theta) * ring * rad,
      y: y * rad,
      z: Math.sin(theta) * ring * rad,
      rgb: color.rgb,
      base: (big ? 6.2 + Math.random() * 2.4 : 2.5 + Math.random() * 2.2) * color.size,
      phase: Math.random() * Math.PI * 2,
      sx: 0, sy: 0, scale: 1, depth: 0, alpha: 0
    })
    order.push(i)
  }

  // 近邻连线：刚体旋转不改变三维距离，故此表可永久复用
  const seen = new Set()
  for (let i = 0; i < n; i++) {
    const a = nodes[i]
    const cand = []
    for (let j = 0; j < n; j++) {
      if (i === j) continue
      const b = nodes[j]
      const d = Math.hypot(a.x - b.x, a.y - b.y, a.z - b.z)
      if (d < 0.62) cand.push({ j, d })
    }
    cand.sort((p, q) => p.d - q.d)
    for (let k = 0; k < Math.min(props.links, cand.length); k++) {
      const j = cand[k].j
      const key = i < j ? `${i}-${j}` : `${j}-${i}`
      if (seen.has(key)) continue
      seen.add(key)
      pairs.push({ a: Math.min(i, j), b: Math.max(i, j), d: cand[k].d })
    }
  }
}

/* ---------------- 尺寸与坐标 ---------------- */
function measure() {
  const el = host.value
  const cv = canvasEl.value
  if (!el || !cv) return false
  const rect = el.getBoundingClientRect()
  W = Math.round(rect.width)
  H = Math.round(rect.height)
  if (W < 40 || H < 40) return false
  dpr = Math.min(window.devicePixelRatio || 1, 2)
  cv.width = Math.round(W * dpr)
  cv.height = Math.round(H * dpr)
  ctx = cv.getContext('2d')
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
  cx = W / 2
  cy = H / 2
  R = Math.min(W, H) * props.radius
  focal = R * 3.1
  return true
}

/* ---------------- 投影 + 绘制 ---------------- */
function project(t) {
  const ry = spin + tiltY
  const rx = -0.16 + tiltX
  const cosY = Math.cos(ry)
  const sinY = Math.sin(ry)
  const cosX = Math.cos(rx)
  const sinX = Math.sin(rx)
  const twinkle = mode === 'run' ? t : 0

  for (const n of nodes) {
    const x1 = n.x * cosY - n.z * sinY
    const z1 = n.x * sinY + n.z * cosY
    const y1 = n.y * cosX - z1 * sinX
    const z2 = n.y * sinX + z1 * cosX

    const s = focal / (focal + z2 * R)
    n.sx = cx + x1 * R * s
    n.sy = cy + y1 * R * s
    n.scale = s
    // s ∈ [0.75, 1.48]，归一化成 0–1 的景深权重
    n.depth = (s - 0.75) / 0.73
    const flicker = Math.sin(twinkle * 0.0011 + n.phase) * 0.1
    n.alpha = Math.min(1, Math.max(0.16, 0.3 + n.depth * 0.78 + flicker))
  }
}

function draw(t) {
  if (!ctx) return
  ctx.clearRect(0, 0, W, H)
  project(t)

  const g = reveal

  // 连线先画，压在粒子之下
  ctx.lineCap = 'round'
  for (const p of pairs) {
    const a = nodes[p.a]
    const b = nodes[p.b]
    const depth = (a.depth + b.depth) * 0.5
    const alpha = (1 - p.d / 0.62) * (0.07 + depth * 0.26) * g
    if (alpha <= 0.006) continue
    ctx.strokeStyle = `rgba(160, 96, 62, ${alpha.toFixed(3)})`
    ctx.lineWidth = 0.6 + depth * 0.6
    ctx.beginPath()
    ctx.moveTo(a.sx, a.sy)
    ctx.lineTo(b.sx, b.sy)
    ctx.stroke()
  }

  // 粒子按 z 从远到近，近处自然覆盖远处。
  // 光晕负责氛围，实心核心负责轮廓——只画光晕会糊成一片雾。
  order.sort((i, j) => nodes[i].scale - nodes[j].scale)
  for (const i of order) {
    const n = nodes[i]
    const glow = n.base * n.scale * 6
    if (glow < 1) continue
    // 光晕只占三成强度，避免多个柔光叠成粉色雾团
    ctx.globalAlpha = n.alpha * 0.36 * g
    ctx.drawImage(sprite(n.rgb), n.sx - glow / 2, n.sy - glow / 2, glow, glow)

    // 实心核心给轮廓。远景只压到 0.4：再低就变成灰褐色脏点，
    // 纵深感交给尺寸与光晕去表达，而不是把颜色压暗。
    const core = Math.max(0.9, n.base * n.scale * 0.62)
    ctx.globalAlpha = (0.4 + n.depth * 0.6) * g
    ctx.fillStyle = `rgb(${n.rgb})`
    ctx.beginPath()
    ctx.arc(n.sx, n.sy, core, 0, Math.PI * 2)
    ctx.fill()
  }
  ctx.globalAlpha = 1
}

/* ---------------- 主循环 ---------------- */
function loop(now) {
  raf = requestAnimationFrame(loop)
  if (!visible || mode !== 'run') return
  const dt = last ? Math.min(now - last, 64) : 16
  last = now

  spin += dt * props.speed
  // 鼠标视差用缓动逼近，避免粒子跟着指针硬跳
  tiltX += (pointerY * 0.34 - tiltX) * 0.05
  tiltY += (pointerX * 0.5 - tiltY) * 0.05
  reveal = Math.min(1, reveal + dt / 900)

  draw(now)
}

function staticFrame() {
  reveal = 1
  last = 0
  draw(0)
}

/* ---------------- 模式判定 ---------------- */
function prefersReduced() {
  return window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches
}

function decideMode() {
  const body = document.body.classList
  if (body.contains('no-particles')) {
    mode = 'off'
  } else if (prefersReduced() || body.contains('less-motion')) {
    mode = 'static'
  } else {
    mode = 'run'
  }

  const cv = canvasEl.value
  if (mode === 'off') {
    cancelAnimationFrame(raf)
    raf = 0
    if (cv) cv.style.visibility = 'hidden'
    return
  }
  if (cv) cv.style.visibility = 'visible'

  if (mode === 'static') {
    cancelAnimationFrame(raf)
    raf = 0
    staticFrame()
    return
  }
  if (!raf) {
    last = 0
    raf = requestAnimationFrame(loop)
  }
}

/* ---------------- 生命周期 ---------------- */
let ro = null
let io = null
let mo = null
let mq = null

function onPointer(e) {
  const cv = canvasEl.value
  if (!cv) return
  const rect = cv.getBoundingClientRect()
  pointerX = Math.max(-1, Math.min(1, (e.clientX - (rect.left + rect.width / 2)) / (rect.width * 0.9)))
  pointerY = Math.max(-1, Math.min(1, (e.clientY - (rect.top + rect.height / 2)) / (rect.height * 0.9)))
}

function onVisibility() {
  visible = !document.hidden
  last = 0
}

onMounted(() => {
  build(props.count)
  // 首次测量可能因容器隐藏（窄窗下 .hero-visual 是 display:none）而失败，
  // 不能在这里 return，否则观察器建不起来，窗口再拉宽也不会补画。
  measure()

  ro = new ResizeObserver(() => {
    if (!measure()) return
    if (mode === 'static') staticFrame()
  })
  ro.observe(host.value)

  io = new IntersectionObserver((es) => {
    visible = es[0].isIntersecting && !document.hidden
    last = 0
  }, { threshold: 0 })
  io.observe(host.value)

  // 设置页切换「缩短动画 / 关闭粒子」时，body 的 class 会变，这里跟着降级
  mo = new MutationObserver(() => decideMode())
  mo.observe(document.body, { attributes: true, attributeFilter: ['class'] })

  mq = window.matchMedia ? window.matchMedia('(prefers-reduced-motion: reduce)') : null
  if (mq && mq.addEventListener) mq.addEventListener('change', decideMode)

  document.addEventListener('visibilitychange', onVisibility)
  window.addEventListener('pointermove', onPointer, { passive: true })

  decideMode()
})

onBeforeUnmount(() => {
  cancelAnimationFrame(raf)
  raf = 0
  if (ro) ro.disconnect()
  if (io) io.disconnect()
  if (mo) mo.disconnect()
  if (mq && mq.removeEventListener) mq.removeEventListener('change', decideMode)
  document.removeEventListener('visibilitychange', onVisibility)
  window.removeEventListener('pointermove', onPointer)
  sprites.clear()
})
</script>

<template>
  <div ref="host" class="particle-field">
    <canvas ref="canvasEl" class="particle-canvas" :style="{ opacity: dim }" aria-hidden="true"></canvas>
  </div>
</template>

<style scoped>
.particle-field {
  position: absolute;
  inset: 0;
  pointer-events: none;
  /* 边缘羽化：粒子不会撞到看不见的方框边界 */
  -webkit-mask-image: radial-gradient(closest-side at 50% 50%, #000 68%, rgba(0, 0, 0, .62) 86%, transparent 100%);
  mask-image: radial-gradient(closest-side at 50% 50%, #000 68%, rgba(0, 0, 0, .62) 86%, transparent 100%);
}
.particle-canvas {
  display: block;
  width: 100%;
  height: 100%;
}
</style>
