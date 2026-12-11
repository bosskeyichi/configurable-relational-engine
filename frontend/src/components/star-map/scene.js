// 3D 星图场景：尘埃层、节点星、发光连线、核心光晕。
//
// 三条硬约束（设计规范 6.5）：
//   1. 粒子必须圆形软边，在 fragment shader 里按距离平滑衰减，不用默认方块
//   2. 全场景合并绘制：尘埃 1 个 draw call、节点 1 个、连线 1 个
//   3. 不开后处理管线（不上 bloom），光晕由 sprite 与顶点 alpha 完成
// 交互与标签在组件层，这里只负责"把数据画成一帧"。
import * as THREE from 'three'
import { buildLayout, nodeSize, NODE_LIMIT } from './layout'
import { GRAPH_FALLBACK_COLOR, GRAPH_DUST_COLORS, graphTypeColors } from '@/utils/constants'

export const DUST_COUNT = 12000
const RING_RADII = [120, 220, 320]
const FLATTEN = 0.42

// 固定种子：尘埃是氛围层，但同一份数据两次进入要看到同一片星空，
// 否则截图对比与"图变了没变"的判断都会失真
let seed = 20260101
function rnd() {
  seed = (seed * 1103515245 + 12345) % 2147483648
  return seed / 2147483648
}
function resetSeed() {
  seed = 20260101
}

// 圆形软边粒子：gl_PointCoord 到中心的距离做平滑衰减，边缘不会出现方块
// 尘埃与节点共用同一套 shader，靠 uScale 区分尺度：
// 尘埃要退成背景质感，节点要能一眼读出结构，两者用同一个系数必然一方抢戏。
const POINT_VERT = `
uniform float uScale;
attribute float aSize;
attribute float aAlpha;
attribute vec3 aColor;
varying float vAlpha;
varying vec3 vColor;
void main() {
  vAlpha = aAlpha;
  vColor = aColor;
  vec4 mv = modelViewMatrix * vec4(position, 1.0);
  // 距离衰减：近处大、远处小，不做 sizeAttenuation 突变
  gl_PointSize = aSize * uScale * (300.0 / max(1.0, -mv.z));
  gl_Position = projectionMatrix * mv;
}
`

const POINT_FRAG = `
varying float vAlpha;
varying vec3 vColor;
void main() {
  vec2 c = gl_PointCoord - vec2(0.5);
  float d = length(c);
  if (d > 0.5) discard;
  float a = smoothstep(0.5, 0.06, d);
  gl_FragColor = vec4(vColor, vAlpha * a);
}
`

const LINE_VERT = `
attribute float aAlpha;
attribute vec3 aColor;
varying float vAlpha;
varying vec3 vColor;
void main() {
  vAlpha = aAlpha;
  vColor = aColor;
  gl_Position = projectionMatrix * modelViewMatrix * vec4(position, 1.0);
}
`

const LINE_FRAG = `
varying float vAlpha;
varying vec3 vColor;
void main() {
  gl_FragColor = vec4(vColor, vAlpha);
}
`

function radialTexture(stops) {
  const size = 256
  const canvas = document.createElement('canvas')
  canvas.width = canvas.height = size
  const ctx = canvas.getContext('2d')
  const g = ctx.createRadialGradient(size / 2, size / 2, 0, size / 2, size / 2, size / 2)
  stops.forEach(([offset, color]) => g.addColorStop(offset, color))
  ctx.fillStyle = g
  ctx.fillRect(0, 0, size, size)
  const tex = new THREE.CanvasTexture(canvas)
  tex.colorSpace = THREE.SRGBColorSpace
  return tex
}

// 尘埃：2–3 层椭圆环带，绕 y 轴缓慢漂移
function buildDust(count = DUST_COUNT) {
  resetSeed()
  const pos = new Float32Array(count * 3)
  const col = new Float32Array(count * 3)
  const size = new Float32Array(count)
  const alpha = new Float32Array(count)
  const c1 = new THREE.Color(GRAPH_DUST_COLORS.outer)
  const c2 = new THREE.Color(GRAPH_DUST_COLORS.inner)

  for (let i = 0; i < count; i++) {
    const band = RING_RADII[i % RING_RADII.length]
    // 环带内部有宽度：0.82–1.18 倍，避免看起来像三条硬边线
    const r = band * (0.82 + rnd() * 0.36)
    const a = rnd() * Math.PI * 2
    pos[i * 3] = Math.cos(a) * r
    pos[i * 3 + 1] = (rnd() - 0.5) * 26 * FLATTEN
    pos[i * 3 + 2] = Math.sin(a) * r * FLATTEN
    const mix = rnd()
    const c = c1.clone().lerp(c2, mix)
    col[i * 3] = c.r
    col[i * 3 + 1] = c.g
    col[i * 3 + 2] = c.b
    size[i] = 0.8 + rnd() * 0.9
    // 沿半径衰减：外环更淡，视觉重心落在中心
    alpha[i] = (0.14 + rnd() * 0.22) * (1 - (r / (RING_RADII[2] * 1.18)) * 0.55)
  }

  const geo = new THREE.BufferGeometry()
  geo.setAttribute('position', new THREE.BufferAttribute(pos, 3))
  geo.setAttribute('aColor', new THREE.BufferAttribute(col, 3))
  geo.setAttribute('aSize', new THREE.BufferAttribute(size, 1))
  geo.setAttribute('aAlpha', new THREE.BufferAttribute(alpha, 1))
  return geo
}

function pointMaterial(scale) {
  return new THREE.ShaderMaterial({
    uniforms: { uScale: { value: scale } },
    vertexShader: POINT_VERT,
    fragmentShader: POINT_FRAG,
    transparent: true,
    depthWrite: false,
    depthTest: true,
    blending: THREE.AdditiveBlending
  })
}

// 尘埃退成背景：小、暗、不抢结构
const DUST_SCALE = 1.0
// 节点是主体：同一个 shader 系数放大 3 倍，读数与结构都靠它
const NODE_SCALE = 3.2

/**
 * 创建星图场景。调用方负责每帧调用 step + render。
 * @param {HTMLCanvasElement} canvas
 * @param {{autoRotate?:number, reduceMotion?:boolean, dust?:number, maxPixelRatio?:number}} opts
 */
export function createStarScene(canvas, opts = {}) {
  const autoRotate = opts.autoRotate ?? 0
  // 可写：系统偏好可能在会话中途变化，由组件通过 setReduceMotion 写回，
  // 避免为一次开关重建整块 WebGL 场景（重建会丢掉相机与布局状态）。
  let reduceMotion = !!opts.reduceMotion

  const renderer = new THREE.WebGLRenderer({
    canvas,
    antialias: true,
    alpha: false,
    // 深度精度不足会让远处的点与线互相穿插，出现"幻影"一样的重影
    logarithmicDepthBuffer: true
  })
  // 上限由调用方按设备能力给：弱设备与移动端渲染 12000 粒尘埃时，DPR3 按 2 会白烧一倍填充率。
  const pixelCap = opts.maxPixelRatio ?? 2
  renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, pixelCap))
  // 底色与 --void-950 保持一致（#080018 深紫黑）。这里必须写字面量：
  // WebGL 的 clearColor 收的是数值，读不到 CSS 变量；改了 token 就要同步改这里，
  // 否则画布底色比周围容器更黑，会出现一圈明显的「画布边框」。
  renderer.setClearColor(0x080018, 1)
  renderer.outputColorSpace = THREE.SRGBColorSpace

  const scene = new THREE.Scene()
  const camera = new THREE.PerspectiveCamera(48, 1, 0.1, 4000)
  // 初始距离按环带最外圈（约 262）取 1.35 倍：整个图一屏放下，节点又不至于缩成点
  camera.position.set(0, 90, 350)
  camera.lookAt(0, 0, 0)

  // —— 尘埃 ——
  const dustGeo = buildDust(opts.dust ?? DUST_COUNT)
  const dust = new THREE.Points(dustGeo, pointMaterial(DUST_SCALE))
  dust.frustumCulled = false
  scene.add(dust)

  // —— 核心光晕：两层 additive sprite（内白青、外光青） ——
  const coreGroup = new THREE.Group()
  const innerTex = radialTexture([
    [0, 'rgba(234,246,255,0.95)'],
    [0.35, 'rgba(234,246,255,0.45)'],
    [1, 'rgba(234,246,255,0)']
  ])
  const outerTex = radialTexture([
    [0, 'rgba(143,216,255,0.55)'],
    [0.4, 'rgba(143,216,255,0.18)'],
    [1, 'rgba(143,216,255,0)']
  ])
  const innerSprite = new THREE.Sprite(
    new THREE.SpriteMaterial({ map: innerTex, blending: THREE.AdditiveBlending, depthWrite: false, transparent: true, opacity: 0.9 })
  )
  innerSprite.scale.set(26, 26, 1)
  const outerSprite = new THREE.Sprite(
    new THREE.SpriteMaterial({ map: outerTex, blending: THREE.AdditiveBlending, depthWrite: false, transparent: true, opacity: 0.35 })
  )
  outerSprite.scale.set(78, 78, 1)
  coreGroup.add(outerSprite, innerSprite)
  scene.add(coreGroup)

  // —— 节点与连线：数据变化时只重建 geometry，材质复用 ——
  let nodePoints = null
  let nodeGeo = null
  let lineSegments = null
  let lineGeo = null
  let layout = null
  let nodeIndex = new Map()
  let adjacency = new Map()
  let edgeRanges = []
  let signature = ''
  // 最近一次算出的视距：签名未变时也要能返回它，否则切跳数后相机停在旧距离
  let lastViewDistance = 460

  const nodeMat = pointMaterial(NODE_SCALE)
  const lineMat = new THREE.ShaderMaterial({
    vertexShader: LINE_VERT,
    fragmentShader: LINE_FRAG,
    transparent: true,
    depthWrite: false,
    blending: THREE.AdditiveBlending
  })

  function dataSignature(data) {
    const nodes = data?.nodes || []
    const edges = data?.edges || []
    // 只认 id 集合：同 id 的节点属性变化不改变布局，不需要重建场景
    return nodes.length + '|' + edges.length + '|' + nodes.map((n) => n.id).join(',') + '|' + edges.map((e) => e.id).join(',')
  }

  function buildNodes(data) {
    const nodes = data?.nodes || []
    const edges = data?.edges || []
    layout = buildLayout(data)
    // 取色与布局用同一份类型清单：两边口径不一致时，扇区按场景分区、
    // 颜色却按静态表兜底，读者会看到"分了组但同色"或"不同组同色"。
    const colors = graphTypeColors(data?.types)
    nodeIndex = new Map()
    adjacency = new Map(nodes.map((n) => [n.id, []]))

    const pos = new Float32Array(nodes.length * 3)
    const col = new Float32Array(nodes.length * 3)
    const size = new Float32Array(nodes.length)
    const alpha = new Float32Array(nodes.length)

    nodes.forEach((n, i) => {
      const p = layout.positions.get(n.id)
      nodeIndex.set(n.id, i)
      pos[i * 3] = p.x
      pos[i * 3 + 1] = p.y
      pos[i * 3 + 2] = p.z
      const c = new THREE.Color(colors[n.label] || GRAPH_FALLBACK_COLOR)
      col[i * 3] = c.r
      col[i * 3 + 1] = c.g
      col[i * 3 + 2] = c.b
      size[i] = nodeSize(p, n.id === layout.centerId)
      // 内环更亮：中心与一跳是读者最先看的位置
      alpha[i] = p.ring === 0 ? 1 : p.ring === 1 ? 0.92 : p.ring === 2 ? 0.78 : 0.62
    })

    for (const e of edges) {
      if (adjacency.has(e.source)) adjacency.get(e.source).push(e.target)
      if (adjacency.has(e.target)) adjacency.get(e.target).push(e.source)
    }

    if (nodeGeo) nodeGeo.dispose()
    nodeGeo = new THREE.BufferGeometry()
    nodeGeo.setAttribute('position', new THREE.BufferAttribute(pos, 3))
    nodeGeo.setAttribute('aColor', new THREE.BufferAttribute(col, 3))
    nodeGeo.setAttribute('aSize', new THREE.BufferAttribute(size, 1))
    nodeGeo.setAttribute('aAlpha', new THREE.BufferAttribute(alpha, 1))
    nodeGeo.computeBoundingSphere()

    if (!nodePoints) {
      nodePoints = new THREE.Points(nodeGeo, nodeMat)
      nodePoints.frustumCulled = false
      scene.add(nodePoints)
    } else {
      nodePoints.geometry = nodeGeo
    }

    // —— 连线：一条边两个顶点，颜色取源节点类型色，alpha 按重要度分三档 ——
    const valid = edges.filter((e) => layout.positions.has(e.source) && layout.positions.has(e.target))
    const lpos = new Float32Array(valid.length * 6)
    const lcol = new Float32Array(valid.length * 6)
    const lalpha = new Float32Array(valid.length * 2)
    edgeRanges = []

    const nodeById = new Map(nodes.map((n) => [n.id, n]))
    valid.forEach((e, i) => {
      const a = layout.positions.get(e.source)
      const b = layout.positions.get(e.target)
      lpos[i * 6] = a.x
      lpos[i * 6 + 1] = a.y
      lpos[i * 6 + 2] = a.z
      lpos[i * 6 + 3] = b.x
      lpos[i * 6 + 4] = b.y
      lpos[i * 6 + 5] = b.z
      const src = nodeById.get(e.source)
      const c = new THREE.Color(colors[src?.label] || GRAPH_FALLBACK_COLOR)
      for (let k = 0; k < 2; k++) {
        lcol[i * 6 + k * 3] = c.r
        lcol[i * 6 + k * 3 + 1] = c.g
        lcol[i * 6 + k * 3 + 2] = c.b
      }
      // 三档：连到中心的最亮，跨环其次，外环最淡
      const span = Math.abs((a.ring || 0) - (b.ring || 0))
      const base = span === 0 ? 0.12 : span === 1 ? 0.22 : 0.3
      lalpha[i * 2] = base
      lalpha[i * 2 + 1] = base
      edgeRanges.push({ source: e.source, target: e.target, base })
    })

    if (lineGeo) lineGeo.dispose()
    lineGeo = new THREE.BufferGeometry()
    lineGeo.setAttribute('position', new THREE.BufferAttribute(lpos, 3))
    lineGeo.setAttribute('aColor', new THREE.BufferAttribute(lcol, 3))
    lineGeo.setAttribute('aAlpha', new THREE.BufferAttribute(lalpha, 1))
    lineGeo.computeBoundingSphere()

    if (!lineSegments) {
      lineSegments = new THREE.LineSegments(lineGeo, lineMat)
      lineSegments.frustumCulled = false
      scene.add(lineSegments)
    } else {
      lineSegments.geometry = lineGeo
    }

    // 相机距离跟着图的尺度走：小图拉近看清楚，大图退远看全貌
    const outer = Math.max(...(layout.rings || []).filter((r) => r.count > 0).map((r) => r.r), 60)
    // 按 FOV 反算距离：可见高度 = 2·dist·tan(fov/2)，要让半径 outer 的环垂直放下，
    // 距离至少 outer/tan(fov/2)。之前用固定倍数，小图会把节点顶到画面外。
    const halfFov = (camera.fov * Math.PI) / 360
    /* 视距必须同时满足两个方向：
     *   垂直：outer / tan(fov/2)
     *   水平：outer / (tan(fov/2) · aspect)
     * 早先只算垂直。画布宽高比通常 >1（本页 1320×904 ≈ 1.46），
     * 水平方向反而更紧；只按垂直算会让转动到侧面时节点被甩出画布，
     * 表现为「一转就飞出屏幕」。取两者较大值才是「整图放得下」。 */
    const aspect = camera.aspect || 1
    const fitV = outer / Math.tan(halfFov)
    const fitH = outer / (Math.tan(halfFov) * Math.max(1, aspect))
    const want = Math.min(700, Math.max(140, Math.max(fitV, fitH) * 1.15))
    camera.position.set(0, want * 0.26, want)
    camera.lookAt(0, 0, 0)

    // 光晕随中心节点度数微调：连接越多，核心越亮
    const centerDegree = layout.positions.get(layout.centerId)?.degree || 0
    const boost = Math.min(1, centerDegree / 12)
    innerSprite.scale.set(24 + boost * 8, 24 + boost * 8, 1)
    outerSprite.scale.set(72 + boost * 24, 72 + boost * 24, 1)

    signature = dataSignature(data)
    lastViewDistance = want
    return { nodeCount: nodes.length, edgeCount: valid.length, centerId: layout.centerId, viewDistance: want }
  }

  function setData(data) {
    /* 签名相同只表示「节点与边的 id 集合没变」，不表示「布局没变」。
     * 切跳数时 1 跳与 2 跳的 id 集可能恰好相同（同一批邻居），
     * 但环层分配、viewDistance、中心节点度数都会变。
     * 早先这里直接 return null，调用方据此跳过 layoutRef 更新，
     * 结果标签用旧布局投影、相机用旧视距——表现就是「换跳数后错位」。
     * 现在无论是否重建，都返回布局与视距，让调用方始终拿到最新值。 */
    if (dataSignature(data) === signature) {
      return { nodeCount: nodeGeo ? nodeGeo.getAttribute('position').count : 0,
        edgeCount: edgeRanges.length, centerId: layout?.centerId, viewDistance: lastViewDistance }
    }
    return buildNodes(data)
  }

  // 悬停：该节点与邻接边提亮，其余降暗
  let hoverId = null
  function setHover(id) {
    if (id === hoverId) return
    hoverId = id
    if (!nodeGeo || !lineGeo) return

    const nAlpha = nodeGeo.getAttribute('aAlpha')
    const nSize = nodeGeo.getAttribute('aSize')
    const neighbors = id ? new Set(adjacency.get(id) || []) : null

    for (const [nid, i] of nodeIndex) {
      const p = layout.positions.get(nid)
      const base = p.ring === 0 ? 1 : p.ring === 1 ? 0.92 : p.ring === 2 ? 0.78 : 0.62
      const dim = id && nid !== id && !neighbors.has(nid) ? base * 0.7 : base
      nAlpha.array[i] = dim
      const s = nodeSize(p, nid === layout.centerId)
      nSize.array[i] = id && nid === id ? s * 1.6 : s
    }
    nAlpha.needsUpdate = true
    nSize.needsUpdate = true

    const lAlpha = lineGeo.getAttribute('aAlpha')
    edgeRanges.forEach((e, i) => {
      const hit = id && (e.source === id || e.target === id)
      const a = hit ? Math.min(0.85, e.base + 0.25) : id ? e.base * 0.55 : e.base
      lAlpha.array[i * 2] = a
      lAlpha.array[i * 2 + 1] = a
    })
    lAlpha.needsUpdate = true
  }

  // 拾取：Points 的 raycast 带阈值，比手写屏幕距离更稳
  const raycaster = new THREE.Raycaster()
  raycaster.params.Points.threshold = 8
  const pointer = new THREE.Vector2()

  function pick(ndcX, ndcY) {
    if (!nodePoints) return null
    pointer.set(ndcX, ndcY)
    raycaster.setFromCamera(pointer, camera)
    const hits = raycaster.intersectObject(nodePoints, false)
    if (!hits.length) return null
    return hits[0].index
  }

  // 标签投影：复用同一个 Vector3 与同一个结果对象。
  // 注释原本只说了复用 Vector3，但返回的 {x,y,z} 仍是每帧新建——
  // 1000 个节点 × 60fps = 每秒 6 万个临时对象，拖拽时正好触发 GC 抖动，
  // 表现为「转的时候偶尔一顿」。返回值对象也必须复用。
  const projVec = new THREE.Vector3()
  const projOut = { x: 0, y: 0, z: 0 }
  function projectPoint(p) {
    projVec.set(p.x, p.y, p.z)
    projVec.project(camera)
    projOut.x = projVec.x
    projOut.y = projVec.y
    projOut.z = projVec.z
    return projOut
  }

  let dustAngle = 0
  function step(dt) {
    // 尘埃漂移：reduced-motion 下停住，静态渲染仍然完整
    if (!reduceMotion) {
      dustAngle += dt * 0.002
      dust.rotation.y = dustAngle
    }
    if (autoRotate && !reduceMotion) {
      dust.rotation.y += dt * autoRotate
    }
  }

  function resize(width, height) {
    if (!width || !height) return
    renderer.setSize(width, height, false)
    camera.aspect = width / height
    camera.updateProjectionMatrix()
  }

  function render() {
    renderer.render(scene, camera)
  }

  function dispose() {
    nodeGeo && nodeGeo.dispose()
    lineGeo && lineGeo.dispose()
    dustGeo.dispose()
    nodeMat.dispose()
    lineMat.dispose()
    innerTex.dispose()
    outerTex.dispose()
    innerSprite.material.dispose()
    outerSprite.material.dispose()
    renderer.dispose()
  }

  function setReduceMotion(next) {
    reduceMotion = !!next
  }

  return {
    camera,
    setData,
    setReduceMotion,
    setHover,
    pick,
    projectPoint,
    step,
    render,
    resize,
    dispose,
    getLayout: () => layout,
    getNodeIndex: () => nodeIndex,
    isWithinLimit: (n) => n <= NODE_LIMIT
  }
}
