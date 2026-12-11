<template>
  <div class="nf page-narrow">
    <div class="state-block page-level">
      <h1 class="state-title">页面不存在</h1>
      <p class="state-desc">这个地址没有对应的页面，可能是链接不完整，或者页面已经改到别的位置。</p>
      <div class="state-actions">
        <el-button type="primary" @click="goHome">回到我的画像</el-button>
        <el-button v-if="canBack" @click="goBack">返回上一页</el-button>
      </div>
    </div>
  </div>
</template>

<script setup>
import { useRouter } from 'vue-router'

/**
 * 404：一句事实 + 一个明确动作（规范 §4.8）。
 * 不做 404 大字装饰，也不写「抱歉」这类道歉语态——用户要的是下一步去哪儿。
 */
const router = useRouter()
const canBack = window.history.length > 1

function goHome() {
  router.replace('/student/portrait')
}
function goBack() {
  router.back()
}
</script>

<style scoped>
.nf {
  padding: 80px 0;
}
</style>
