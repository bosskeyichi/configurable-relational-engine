<template>
  <div class="login-page">
    <StarDust :density="1200" />

    <div ref="rootEl" class="login-grid">
      <div class="brand-side">
        <h1 class="brand-title">{{ PRODUCT_NAME }}</h1>
        <p class="brand-desc">把人、事、关系放进同一张图里看。</p>
        <ul class="brand-points">
          <li>关系图按学期累积，谁和谁同过课、进过同一个社群，一屏能看完。</li>
          <li>画像与推荐每天重算一次，页面上标的是数据产出时间，不是打开时间。</li>
        </ul>
      </div>

      <div class="form-side">
        <div class="form-card">
          <h2 class="form-title">登录</h2>
          <el-form ref="formRef" :model="form" :rules="rules" label-position="top" @keyup.enter="submit">
            <el-form-item prop="account" label="学号 / 工号">
              <el-input v-model="form.account" placeholder="请输入学号或工号" clearable />
            </el-form-item>
            <el-form-item prop="password" label="密码">
              <el-input v-model="form.password" type="password" placeholder="请输入密码" show-password />
            </el-form-item>
            <p v-if="errorText" class="form-error" role="alert">{{ errorText }}</p>
            <el-button type="primary" class="submit" :loading="loading" @click="submit">登录</el-button>
          </el-form>
          <p class="form-note">账号由管理员开通。忘记密码请联系所在学院的教学秘书重置。</p>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import StarDust from '@/components/StarDust.vue'
import { useUserStore } from '@/stores/user'
import { useSceneUi } from '@/stores/sceneUi'
import { CODE, PRODUCT_NAME } from '@/utils/constants'
import { heroAssemble } from '@/motion'
import { playOncePerSession } from '@/utils/motionSession'

/**
 * 登录页：深色域唯一的表单场景，星尘底提供空间感但不参与交互。
 *
 * 动效（规范 §5.1）：heroAssemble 是 --dur-4 级的一次性编排，整屏只跑一次，
 * 且只在首次进入时跑——重新登录属于高频场景，那时应当直接呈现。
 * 表单错误就地显示在按钮上方，不弹 toast（§4.7：toast 只承载非阻断提示）。
 */
const router = useRouter()
const route = useRoute()
const user = useUserStore()

const rootEl = ref(null)
const formRef = ref(null)
const loading = ref(false)
const errorText = ref('')
const form = reactive({ account: '', password: '' })

const rules = {
  account: [{ required: true, message: '请输入学号或工号', trigger: 'blur' }],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 6, message: '密码至少 6 位', trigger: 'blur' }
  ]
}

// 错误提示只给结论与下一步，错误码进控制台不进界面
const ERR_TEXT = {
  [CODE.BAD_CREDENTIAL]: '账号或密码不对，请重新输入',
  [CODE.ACCOUNT_LOCKED]: '连续失败次数过多，账号已临时锁定，请 15 分钟后再试',
  [CODE.ACCOUNT_DISABLED]: '账号已停用，请联系管理员开通'
}

async function submit() {
  errorText.value = ''
  const ok = await formRef.value?.validate().catch(() => false)
  if (!ok) return
  loading.value = true
  try {
    const session = await user.login({ account: form.account, password: form.password })
    const redirect = route.query.redirect
    /* 登录即切场景：账号带了所属场景就刷新场景声明，再按该场景的首屏落地。
     * 不刷新的话菜单与页面标题还是上一个账号的场景口径，
     * 员工登录后会看到学生的「我的画像」入口。 */
    await applySceneAfterLogin(session?.sceneId)
    router.replace(redirect ? decodeURIComponent(String(redirect)) : landingPath(session?.sceneId))
  } catch (err) {
    if (err?.code) console.warn('[login] 登录失败 code=' + err.code)
    errorText.value = ERR_TEXT[err?.code] || err?.userMessage || '登录失败，请稍后再试'
  } finally {
    loading.value = false
  }
}

/* 场景落地页：三个业务域各取自己 persona.me 对应的那一页。 */
const SCENE_LANDING = {
  campus: '/student/portrait',
  enterprise: '/enterprise/profile',
  hospital: '/hospital/shift'
}

function landingPath(sceneId) {
  return SCENE_LANDING[sceneId] || '/student/portrait'
}

async function applySceneAfterLogin(sceneId) {
  const scene = useSceneUi()
  // 账号自带场景时强制重拉，避免沿用上一个账号的场景声明
  await scene.refresh(!!sceneId).catch(() => {})
}

onMounted(() => {
  // 首次组装：品牌区先落位，表单随后（父先子后，单段 480ms）。
  // 同一会话只播一次：退出登录回到登录页属于高频路径，重放会拖慢重新输入。
  if (rootEl.value && playOncePerSession('login-hero')) {
    heroAssemble(rootEl.value, {
      steps: [
        { selector: '.brand-side', y: 12, delay: 0 },
        { selector: '.form-card', y: 12, delay: 120 }
      ]
    })
  }
})
</script>

<style scoped>
.login-page {
  position: relative;
  min-height: 100vh;
  background: var(--void-950);
  overflow: hidden;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
}

.login-grid {
  position: relative;
  display: grid;
  grid-template-columns: minmax(0, 1fr) 400px;
  align-items: center;
  /* 间距从 48 拉到 96：参考图的左右两栏之间有大段空白，
   * 48px 在 1440 宽下让两栏显得贴在一起，像表单页而不是产品页。 */
  gap: 96px;
  width: 100%;
  /* 1120 改成 1240：1440 视口下原宽度只占 78%，两侧空白过多、
   * 内容缩在中间显得「小气」。1240 让主体更饱满，仍留出安全边距。 */
  max-width: 1240px;
}

/* 左侧只有产品名、一句业务语言与两条事实：技术栈罗列不是给用户看的信息 */
.brand-side {
  padding-left: 8px;
  min-width: 320px;
}
.brand-title {
  margin: 0 0 16px;
  /* 品牌标题 48px：登录页是唯一没有数据干扰的整屏，标题足够大
   * 才有「这是产品」的第一印象。参考 Shape / Control 的整屏单标题。
   * line-height 必须大于 font-size（原 36 < 40，中文字形会被上下裁切）。 */
  font-size: 48px;
  line-height: 58px;
  font-weight: 650;
  letter-spacing: -0.01em;
  color: var(--snow-1);
}
.brand-desc {
  margin: 0 0 32px;
  font-size: 15px;
  line-height: 24px;
  color: var(--snow-2);
  max-width: 420px;
}
.brand-points {
  margin: 0;
  padding-left: 16px;
  max-width: 360px;
  color: var(--snow-3);
  font-size: 12px;
  line-height: 18px;
}
.brand-points li + li {
  margin-top: 8px;
}

/* 表单块：深色面板 + 发光 hairline，圆角 10，内边距 32 */
.form-card {
  /* 深色卡片用略亮一档的底色 + 明显圆角：参考 wope 的深色卡片
   * 靠「亮度差 + 细描边」分层，不用发光。原 line-glow 是青色描边，
   * 在紫调底上偏冷，改成中性半透明白。 */
  background: var(--void-800);
  border: 1px solid rgba(255, 255, 255, 0.08);
  border-radius: var(--r-lg);
  padding: 32px;
  box-shadow: var(--shadow-void);
}
.form-title {
  margin: 0 0 24px;
  font-size: 15px;
  line-height: 22px;
  font-weight: 600;
  color: var(--snow-1);
}
.form-card :deep(.el-form-item__label) {
  color: var(--snow-2);
  font-size: 12px;
  line-height: 18px;
  padding-bottom: 4px;
}
.form-card :deep(.el-input__wrapper) {
  background: var(--void-900);
  box-shadow: inset 0 0 0 1px var(--void-700);
  border-radius: var(--r-sm);
}
.form-card :deep(.el-input__wrapper.is-focus) {
  box-shadow: inset 0 0 0 1px var(--glow);
}
.form-card :deep(.el-input__inner) {
  color: var(--snow-1);
}
.form-card :deep(.el-input__inner::placeholder) {
  color: var(--snow-3);
}
.form-card :deep(.el-form-item) {
  margin-bottom: 16px;
}
/* 表单错误就地显示：句式是「发生了什么 + 现在能做什么」 */
.form-error {
  margin: 0 0 12px;
  border-left: 2px solid var(--danger);
  padding: 4px 0 4px 8px;
  font-size: 12px;
  line-height: 18px;
  color: var(--snow-2);
}
.submit {
  width: 100%;
  /* 与全站 default 按钮同高（§4.1：default 32px）；36px 是 v1.1 的旧值 */
  height: 32px;
  margin-top: 4px;
}
.form-note {
  margin: 16px 0 0;
  font-size: 12px;
  line-height: 18px;
  color: var(--snow-3);
}

/* 断点统一并入 768：959px 那套自成体系的断点会与全站其余页面错位 */
@media (max-width: 767px) {
  .login-grid {
    grid-template-columns: minmax(0, 1fr);
    gap: 24px;
    max-width: 420px;
  }
  .brand-side {
    text-align: center;
    padding-left: 0;
  }
  .brand-points {
    text-align: left;
    margin: 0 auto;
  }
  .brand-desc {
    margin: 0 auto 16px;
  }
  .brand-title {
    font-size: 22px;
    line-height: 30px;
  }
  .form-card {
    padding: 24px;
  }
  /* 触控目标：32px 是鼠标尺度的高度，手指点不准。
     767 断点放到 44px，桌面尺寸不变。 */
  .submit {
    height: 44px;
  }
}
</style>
