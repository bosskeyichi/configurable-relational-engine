// 动效样式表的引入入口。
//
// 为什么单独一个文件而不是在 index.js 里直接 import：
// node --test 会 import index.js 做断言，而 Node 不认识 .css。
// 把 CSS 引入隔离到这里后，单测只碰纯逻辑，浏览器侧由这个文件把样式带进包。
//
// 页面接入：
//   import '@/motion/styles.js'      // 一次性，放在路由级入口或 App.vue 的 script
//   import { enterStagger } from '@/motion'
//
// 只引样式、不引 JS 引擎也成立：CSS 持续态即使没有 GSAP 也能工作。
import '../styles/motion.css'

export { CLASSES, STYLED_CLASSES } from './css.js'
