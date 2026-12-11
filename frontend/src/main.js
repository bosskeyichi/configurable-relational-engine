import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import * as ElementPlusIconsVue from '@element-plus/icons-vue'
import 'element-plus/dist/index.css'
import '@/styles/index.css'
// 动效层的持续态样式（骨架屏、一次性入场类、三档降级）与 JS 层共用同一份类名契约
import '@/styles/motion.css'

import App from './App.vue'
import router from './router'
import { installMotion } from '@/motion'

const app = createApp(App)

// 图标全局注册（菜单/按钮用字符串名引用）
for (const [key, component] of Object.entries(ElementPlusIconsVue)) {
  app.component(key, component)
}

// 动效层接入：读环境信号定档位、把档位类写到根节点、跟随系统偏好变化。
// 必须在 mount 之前完成，否则首帧会先按无动效渲染再跳变。
installMotion(app)

app.use(createPinia())
app.use(router)
app.use(ElementPlus, { locale: zhCn, size: 'default' })

app.mount('#app')
