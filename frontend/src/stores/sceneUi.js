import { ref, computed } from 'vue'
import { sceneApi } from '@/api'

// 当前场景的界面声明。
// 单独存一份而不是每个页面自己拉：菜单、页头、页面标题都要用它，
// 各自拉一次会出现「菜单已换、标题还没换」的半更新状态。
const ui = ref(null)
const sceneId = ref('')
const sceneName = ref('')
/* 场景能力清单（errand / dispatch / location）。
 * 与 nav 分开：nav 说「这个业务域有哪些页」，ability 说「这套引擎在这里提供什么能力」。
 * 接单闭环、跑腿代办属于后者——它们不是某个场景专属的页，
 * 而是依赖 dispatch/errand 事件是否存在。 */
const abilities = ref([])
let loading = null

const DEFAULT_PERSONA = { label: '学生端', me: '我的画像', peer: '同学' }

const persona = computed(() => ({
  label: ui.value?.personaLabel || DEFAULT_PERSONA.label,
  me: ui.value?.personaMe || DEFAULT_PERSONA.me,
  peer: ui.value?.personaPeer || DEFAULT_PERSONA.peer,
}))

// 该页面在当前场景是否启用。
// nav 为空表示场景没声明限制，一律放行：漏配一个场景不该让整站菜单变空。
function allowsPage(pageKey) {
  if (!pageKey) return true
  const nav = ui.value?.nav
  if (!Array.isArray(nav) || !nav.length) return true
  return nav.includes(pageKey)
}

// 页面在当前场景下的标题。没配就用路由里的默认标题。
function pageTitle(pageKey, fallback) {
  const labels = ui.value?.labels
  if (!pageKey || !labels) return fallback
  return labels[pageKey] || fallback
}

// 该能力在当前场景是否可用。未声明 ability 的页面不受影响。
function allowsAbility(ability) {
  if (!ability) return true
  return Array.isArray(abilities.value) && abilities.value.includes(ability)
}

async function refresh(force) {
  if (loading && !force) return loading
  loading = (async () => {
    try {
      const cur = await sceneApi.current()
      sceneId.value = cur?.sceneId || 'campus'
      sceneName.value = cur?.name || sceneId.value
      ui.value = cur?.ui || null
      abilities.value = Array.isArray(cur?.abilities) ? cur.abilities : []
    } catch {
      // 拉不到就退回中性声明：菜单保持全量，不让一次网络抖动把功能藏起来
      ui.value = null
    } finally {
      loading = null
    }
  })()
  return loading
}

export function useSceneUi() {
  return { ui, sceneId, sceneName, abilities, persona, allowsPage, allowsAbility, pageTitle, refresh }
}
