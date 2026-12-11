<template>
  <canvas ref="cv" class="star-dust" aria-hidden="true"></canvas>
</template>

<script setup>
import { onMounted, onUnmounted, ref } from 'vue'
import { getPolicy } from '@/motion'

/**
 * 登录页星尘底：静态缓漂移的浅层粒子，与星图同色系但无交互、无光照计算。
 * 为什么不用 CSS 光斑：三色 radial-gradient 是最典型的模板装饰，去色后只剩一团糊。
 * 粒子数与漂移速度压低到只提供"深空"质感，不抢表单注意力。
 */
const props = defineProps({
  density: { type: Number, default: 1200 }
})

const cv = ref(null)
let raf = null
let ro = null
let points = []

function build(w, h) {
  const dpr = Math.min(window.devicePixelRatio || 1, 2)
  cv.value.width = Math.max(1, Math.floor(w * dpr))
  cv.value.height = Math.max(1, Math.floor(h * dpr))
  const ctx = cv.value.getContext('2d')
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0)

  // 固定种子：同一屏宽两次进入看到同一片星尘，避免刷新时整片重排
  let seed = 20260101 + Math.round(w)
  const rnd = () => {
    seed = (seed * 1664525 + 1013904223) % 4294967296
    return seed / 4294967296
  }

  points = Array.from({ length: props.density }, () => ({
    x: rnd() * w,
    y: rnd() * h,
    r: 0.4 + rnd() * 1.1,
    a: 0.15 + rnd() * 0.5,
    vx: (rnd() - 0.5) * 0.05,
    vy: (rnd() - 0.5) * 0.05
  }))
}

function draw(w, h) {
  const ctx = cv.value?.getContext('2d')
  if (!ctx) return
  ctx.clearRect(0, 0, w, h)
  for (const p of points) {
    ctx.beginPath()
    ctx.arc(p.x, p.y, p.r, 0, Math.PI * 2)
    ctx.fillStyle = 'rgba(143, 216, 255, ' + p.a + ')'
    ctx.fill()
  }
}

function tick() {
  const el = cv.value
  if (!el) return
  const w = el.clientWidth
  const h = el.clientHeight
  for (const p of points) {
    p.x += p.vx
    p.y += p.vy
    if (p.x < 0) p.x = w
    if (p.x > w) p.x = 0
    if (p.y < 0) p.y = h
    if (p.y > h) p.y = 0
  }
  draw(w, h)
  raf = requestAnimationFrame(tick)
}

// 动效策略由 @/motion 的运行时统一判定：各组件自行 matchMedia 会出现
// 「图表停了、星尘还在动」的半降级（规范 §5.6）
const policy = getPolicy()
const reduce = !policy.allowContinuous

onMounted(() => {
  const el = cv.value
  if (!el) return
  build(el.clientWidth, el.clientHeight)
  draw(el.clientWidth, el.clientHeight)
  if (!reduce) raf = requestAnimationFrame(tick)
  ro = new ResizeObserver(() => {
    if (!cv.value) return
    build(cv.value.clientWidth, cv.value.clientHeight)
    draw(cv.value.clientWidth, cv.value.clientHeight)
  })
  ro.observe(el)
})

onUnmounted(() => {
  if (raf) cancelAnimationFrame(raf)
  ro && ro.disconnect()
})
</script>

<style scoped>
.star-dust {
  position: absolute;
  inset: 0;
  width: 100%;
  height: 100%;
  display: block;
  pointer-events: none;
}
</style>
