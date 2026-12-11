// 屏幕空间标签避让。
//
// 为什么不用 3D 贴字：贴字会随相机旋转变成斜片、互相穿插，是"堆叠"的观感来源之一。
//
// 为什么不用固定网格：早先用 64px 网格占位，但标签宽度是随文字变的
// （「张三」约 42px，「青年志愿者协会」约 96px）。网格只能保证「格子不重复」，
// 保证不了「矩形不重叠」——于是长标签会压住邻近的短标签，
// 而密集区又会因为格子被占而大量隐藏，表现就是「有时候不显示名称」。
//
// 现在改成按真实包围盒做碰撞检测：标签尺寸由「字数 × 字号 + 内边距」估算，
// 只与已放置的矩形比较，重叠才隐藏。O(n²) 但 n 最多 60，每帧可接受。

export const LABEL_CELL = 64

/** 估算标签像素宽度：中文按 1em、英文数字按 0.55em，加左右内边距与描边。 */
export function estimateLabelWidth(text, fontSize = 11) {
  let w = 0
  for (const ch of String(text || '')) {
    // 中日韩统一表意文字、全角标点按 1em，其余按 0.55em
    w += /[\u3000-\u9fff\uff00-\uffef]/.test(ch) ? fontSize : fontSize * 0.55
  }
  return Math.ceil(w) + 20 // 左右 padding 9*2 + 描边 2
}

const LABEL_HEIGHT = 22 // 2px padding*2 + 16px line-height + 2px border

/**
 * @param {Array<{id:string, x:number, y:number, priority:number, name?:string}>} items 已投影到屏幕的候选标签
 * @param {{max?:number, cell?:number, width?:number, height?:number, fontSize?:number}} opts
 * @returns {{ visible: string[], hidden: string[] }}
 */
export function layoutLabels(items, opts = {}) {
  const max = opts.max ?? 60
  const width = opts.width ?? Infinity
  const height = opts.height ?? Infinity
  const fontSize = opts.fontSize ?? 11
  /* 宿主浮层禁区：这些矩形被面板/工具条占住，标签放上去会被压住 */
  const blocked = opts.blocked || []

  const sorted = [...items].sort((a, b) => b.priority - a.priority || String(a.id).localeCompare(String(b.id)))
  const placed = []
  const visible = []
  const hidden = []
  /* id → 修正后的锚点 y（避开浮层后的位置）。未修正的不出现在这里。 */
  const adjusted = {}

  for (const item of sorted) {
    if (visible.length >= max) { hidden.push(item.id); continue }
    if (item.x < 0 || item.y < 0 || item.x > width || item.y > height) { hidden.push(item.id); continue }

    // 标签以 (x,y) 为锚点做 translate(-50%, -150%)，据此算包围盒
    const w = estimateLabelWidth(item.name || item.id, fontSize)
    const h = LABEL_HEIGHT
    const left = item.x - w / 2
    const right = item.x + w / 2
    const top = item.y - h * 1.5
    const bottom = item.y - h * 0.5

    // 与已放置矩形重叠则隐藏（留 4px 呼吸间隙）
    const GAP = 4
    const clash = placed.some((r) =>
      left < r.right + GAP && right > r.left - GAP && top < r.bottom + GAP && bottom > r.top - GAP)

    if (clash) { hidden.push(item.id); continue }
    /* 落在宿主浮层内：优先把标签推到面板上方，而不是直接隐藏。
     * 隐藏会让「明明有这个节点却没有名字」，信息损失比位置偏移更严重。
     * 推上去后仍要重新做重叠检测；推不开才隐藏。 */
    let finalLeft = left, finalRight = right, finalTop = top, finalBottom = bottom
    const under = blocked.find((r) =>
      finalLeft < r.right && finalRight > r.left && finalTop < r.bottom && finalBottom > r.top)
    if (under) {
      const shift = finalBottom - under.top + 6
      finalTop -= shift
      finalBottom -= shift
      const clashAfter = placed.some((r) =>
        finalLeft < r.right + GAP && finalRight > r.left - GAP && finalTop < r.bottom + GAP && finalBottom > r.top - GAP)
      if (clashAfter || finalTop < 0) { hidden.push(item.id); continue }
    }
    placed.push({ left: finalLeft, right: finalRight, top: finalTop, bottom: finalBottom })
    /* 把移位后的锚点写回：调用方按 anchorY 渲染，
     * 否则标签仍画在原位置（被面板压住）。 */
    visible.push(item.id)
    adjusted[item.id] = finalTop + LABEL_HEIGHT * 1.5
  }
  return { visible, hidden, adjusted }
}
