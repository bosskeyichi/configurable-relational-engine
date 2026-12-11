import { createRouter, createWebHashHistory } from 'vue-router'
import { useUserStore } from '@/stores/user'
import { useSceneUi } from '@/stores/sceneUi'
import { PRODUCT_NAME, ROLE } from '@/utils/constants'

/**
 * 路由与守卫 —— 对接 ADR-06 双层鉴权：
 * L1 路径级：meta.roles（角色白名单），与网关 /api/admin/**、/api/teacher/** 规则一致
 * L2 权限点级：meta.perm（对应后端 @PreAuthorize 权限点）
 * 注意：前端守卫只做体验优化，真正的拦截在后端（§9.4：不得只靠前端隐藏菜单做权限）
 */
const routes = [
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/login/LoginView.vue'),
    meta: { public: true, title: '登录' }
  },
  {
    path: '/screen',
    name: 'screen',
    component: () => import('@/views/screen/ScreenView.vue'),
    meta: { title: '数据大屏', roles: [], icon: 'DataBoard' }
  },
  {
    path: '/',
    component: () => import('@/layouts/BasicLayout.vue'),
    /* 首页按场景决定，不能写死学生画像页。
     *
     * 写死的后果：企业/医院账号登录后落到 /student/portrait，该页的 page 键
     * （portrait）不在企业/医院的 ui.nav 里，L3 场景校验直接判 403，
     * 用户看到「当前场景不支持」——像功能没做，其实只是入口走错了页。
     * 三个场景的首页取各自 ui.nav 的第一项。 */
    redirect: () => {
      /* 场景从登录响应里取（user.sceneId，随 session 持久化）。
       * 不能用 sceneUi.sceneId：那个是进布局后异步拉的 /scene/current，
       * 在 redirect 这一刻还没有值，回落成 campus 会把企业账号又送回学生页。 */
      let scene = ''
      try {
        const store = useUserStore()
        scene = String(store.user?.sceneId || '').toLowerCase()
        if (!scene && store.token) {
          /* 兜底：老会话的 localStorage 里没有 sceneId（登录响应补字段之前存的）。
           * 场景一定在 JWT 里（网关据此注入 X-User-Scene），从载荷解出来即可，
           * 不强制用户重新登录。解不出来就按默认场景走。 */
          const payload = String(store.token).split('.')[1]
          if (payload) {
            const json = decodeURIComponent(escape(atob(payload.replace(/-/g, '+').replace(/_/g, '/'))))
            scene = String(JSON.parse(json).sceneId || '').toLowerCase()
          }
        }
      } catch {
        // store 还没初始化或 token 解不开：按默认场景走
      }
      const byScene = {
        campus: '/student/portrait',
        enterprise: '/enterprise/profile',
        hospital: '/hospital/timeline'
      }
      return byScene[scene] || '/student/portrait'
    },
    children: [
      // ===== 学生端 =====
      {
        path: 'student/portrait',
        name: 'student-portrait',
        component: () => import('@/views/student/PortraitView.vue'),
        meta: { title: '我的画像', icon: 'User', group: '学生端', page: 'portrait' }
      },
      {
        path: 'student/graph',
        name: 'student-graph',
        component: () => import('@/views/student/GraphView.vue'),
        meta: { title: '知识图谱', icon: 'Share', group: '学生端', page: 'graph' }
      },
      {
        path: 'student/recommend',
        name: 'student-recommend',
        component: () => import('@/views/student/RecommendView.vue'),
        meta: { title: '智能推荐', icon: 'Star', group: '学生端', page: 'recommend' }
      },
      {
        path: 'student/ai',
        name: 'student-ai',
        component: () => import('@/views/student/AiChatView.vue'),
        meta: { title: 'AI 助手', icon: 'ChatDotRound', group: '学生端', page: 'assistant' }
      },
      {
        path: 'student/errand',
        name: 'student-errand',
        component: () => import('@/views/student/ErrandPlazaView.vue'),
        // 跑腿是学生自己的事：发布求助、接单跑腿都在学生端。
        // 之前只做在管理端是错的——管理员不该替学生发布跑腿。
        meta: { title: '跑腿代办', icon: 'Van', group: '学生端', page: 'errand', ability: 'errand' }
      },
      // ===== 通用 =====
      {
        path: 'messages',
        name: 'messages',
        component: () => import('@/views/common/MessageView.vue'),
        /* 三个业务域共用的沟通页，所以挂在「学生端」分组下：
         * 这个分组名会被 groupLabel 收敛成当前场景的 persona（员工端 / 医护端），
         * 一页三端复用，不必为同一份界面复制三条路由。
         * 仍带 page 键：入口可见性跟其它页面一样由场景 ui.nav 声明，不在页面里判 sceneId。 */
        meta: { title: '站内消息', icon: 'ChatLineRound', group: '学生端', page: 'messages' }
      },
      {
        path: 'who-can-help',
        name: 'who-can-help',
        component: () => import('@/views/common/WhoCanHelpView.vue'),
        /* 三端通用：校园、企业、医院里都可能要问「这件事找谁」。
         * group 写「学生端」与 messages 同口径——它会被 groupLabel 收敛成当前 persona，
         * 写死某个端名会让另外两个场景的菜单多出一个不存在的分组。 */
        meta: { title: '谁能帮我', icon: 'Search', group: '学生端', page: 'who-can-help' }
      },
      // ===== 管理后台 =====
      {
        path: 'admin/students',
        name: 'admin-students',
        component: () => import('@/views/admin/StudentsView.vue'),
        meta: { title: '学生管理', icon: 'UserFilled', group: '管理后台', roles: [ROLE.ADMIN, ROLE.TEACHER, ROLE.COUNSELOR], perm: 'user:student:list', page: 'students' }
      },
      {
        path: 'admin/warnings',
        name: 'admin-warnings',
        component: () => import('@/views/admin/WarningsView.vue'),
        meta: { title: '预警中心', icon: 'Warning', group: '管理后台', roles: [ROLE.ADMIN, ROLE.COUNSELOR], perm: 'realtime:warning:list', page: 'warnings' }
      },
      {
        path: 'admin/data',
        name: 'admin-data',
        component: () => import('@/views/admin/DataView.vue'),
        meta: { title: '湖仓数据', icon: 'Files', group: '管理后台', roles: [ROLE.ADMIN, ROLE.TEACHER], perm: 'data:overview', page: 'lakehouse' }
      },
      {
        path: 'admin/audit',
        name: 'admin-audit',
        component: () => import('@/views/admin/AuditView.vue'),
        // 只读面板：写入口在运维侧（内部令牌 / 运维脚本），前端不给按钮。
        // 鉴权与后端 AuditController 同口径（U-01，7d48eb4 起 ADMIN-only）：前后端一层拦截就够，
        // 不做「前端藏入口、后端拦请求」的双层不一致。
        meta: { title: '写入审计', icon: 'DocumentChecked', group: '管理后台', roles: [ROLE.ADMIN] }
      },
      {
        path: 'admin/settings',
        name: 'admin-settings',
        component: () => import('@/views/admin/SettingsView.vue'),
        meta: { title: '系统设置', icon: 'Setting', group: '管理后台', roles: [ROLE.ADMIN] }
      },
      {
        path: 'admin/users',
        name: 'admin-users',
        component: () => import('@/views/admin/UsersView.vue'),
        meta: { title: '用户与权限', icon: 'Avatar', group: '管理后台', roles: [ROLE.ADMIN], perm: 'auth:user:list', page: 'users' }
      },
      {
        path: 'admin/tenants',
        name: 'admin-tenants',
        component: () => import('@/views/admin/TenantsView.vue'),
        // 只读运维视图：名单与配额的写入仍走配置发布，前端不给编辑入口。
        // 角色只放 ADMIN 是「谁能看到这一页」，真正的数据访问还要平台运维令牌（后端只认它）。
        meta: { title: '租户守卫', icon: 'OfficeBuilding', group: '管理后台', roles: [ROLE.ADMIN] }
      },
      {
        path: 'enterprise/profile',
        name: 'enterprise-profile',
        component: () => import('@/views/enterprise/ProfileView.vue'),
        /* 本人页按场景 persona.me 命名：企业叫「我的档案」，医院叫「我的排班」。
         * 页面是否出现在菜单由 meta.page 与场景 ui.nav 比对决定，不在页面里判 sceneId。 */
        meta: { title: '我的档案', icon: 'User', group: '员工端', page: 'profile' }
      },
      {
        path: 'enterprise/org',
        name: 'enterprise-org',
        component: () => import('@/views/enterprise/OrgChartView.vue'),
        /* 行业专属视图：只在切到对应场景时才有数据，
         * 但入口常驻——否则切了场景却找不到页面，会以为没实现。 */
        /* EMPLOYEE 必须列进来：这一页是给企业内部人看的组织架构，
         只放 ADMIN/TEACHER 会让员工点进来看到「无权访问」——菜单里有、点进去进不去。 */
        meta: { title: '组织架构', icon: 'OfficeBuilding', group: '行业视图', roles: [ROLE.ADMIN, ROLE.TEACHER, ROLE.EMPLOYEE], page: 'org' }
      },
      {
        path: 'enterprise/collab',
        name: 'enterprise-collab',
        component: () => import('@/views/enterprise/CollabNetworkView.vue'),
        /* 项目协作网络与组织架构同属行业视图：数据只在企业场景的图里，
         * 入口常驻，否则切了场景却找不到页面，会以为没实现。
         * 页面内的空态自己说明「这个场景没有项目实体」，不在这里判 sceneId。 */
        meta: { title: '项目协作网络', icon: 'Connection', group: '行业视图', roles: [ROLE.ADMIN, ROLE.TEACHER, ROLE.EMPLOYEE], page: 'collab' }
      },
      {
        path: 'hospital/shift',
        name: 'hospital-shift',
        component: () => import('@/views/hospital/ShiftView.vue'),
        meta: { title: '我的排班', icon: 'Calendar', group: '医护端', page: 'shift' }
      },
      {
        path: 'hospital/timeline',
        name: 'hospital-timeline',
        component: () => import('@/views/hospital/CareTimelineView.vue'),
        /* DOCTOR 同理：诊疗时间线是医护自己的页面。 */
        meta: { title: '诊疗时间线', icon: 'FirstAidKit', group: '行业视图', roles: [ROLE.ADMIN, ROLE.TEACHER, ROLE.DOCTOR], page: 'timeline' }
      },
      {
        path: 'hospital/conflict',
        name: 'hospital-conflict',
        component: () => import('@/views/hospital/ConflictView.vue'),
        /* 冲突检测读的是全院子图，不是某个人的排班，所以与时间线同组、同角色门槛。
         * 页面是否出现在菜单仍由 meta.page 与场景 ui.nav 比对决定，不在页面里判 sceneId。 */
        meta: { title: '排班冲突检测', icon: 'Warning', group: '行业视图', roles: [ROLE.ADMIN, ROLE.TEACHER, ROLE.DOCTOR], page: 'conflict' }
      },
      {
        path: 'admin/solutions',
        name: 'admin-solutions',
        component: () => import('@/views/admin/SolutionView.vue'),
        // 方案页展示的是跨业务域的能力说明，与场景页同等权限
        meta: { title: '行业解决方案', icon: 'Compass', group: '管理后台', roles: [ROLE.ADMIN, ROLE.TEACHER] }
      },
      {
        path: 'admin/map',
        name: 'admin-map',
        component: () => import('@/views/admin/LiveMapView.vue'),
        // 定位数据带位置隐私，范围比普通管理页更紧：只给管理员与教师看全局态势
        meta: { title: '实时地图', icon: 'Location', group: '管理后台', roles: [ROLE.ADMIN, ROLE.TEACHER] }
      },
      {
        path: 'admin/scenes',
        name: 'admin-scenes',
        component: () => import('@/views/admin/ScenesView.vue'),
        // 场景工作台：看当前生效的场景包，并对多个场景做跨场景联合查询。
        // 学生的数据范围是 SELF，跨场景查询会绕开按班级/院系的收敛，
        // 所以后端限定 ADMIN/TEACHER，这里保持一致。
        meta: { title: '场景与跨场景', icon: 'Grid', group: '管理后台', roles: [ROLE.ADMIN, ROLE.TEACHER] }
      },
      {
        path: 'admin/orders',
        name: 'admin-orders',
        component: () => import('@/views/admin/OrdersView.vue'),
        // 接单闭环：发布→接单→完成→评价→取消，五段都能操作。
        // 这组接口属于 service-dispatch 场景包，当前场景不是它时整页显示「本场景不支持」。
        meta: { title: '接单闭环', icon: 'Tickets', group: '管理后台', roles: [ROLE.ADMIN, ROLE.TEACHER, ROLE.COUNSELOR], ability: 'dispatch' }
      },
      {
        path: 'admin/errand',
        name: 'admin-errand',
        component: () => import('@/views/admin/ErrandView.vue'),
        // 跑腿代办：发布→接单→取件→送达→确认，用来验证同一套引擎换配置承载第二个业务流程。
        meta: { title: '跑腿代办', icon: 'Van', group: '管理后台', roles: [ROLE.ADMIN, ROLE.TEACHER, ROLE.COUNSELOR], ability: 'errand' }
      }
    ]
  },
  {
    path: '/403',
    name: 'forbidden',
    component: () => import('@/views/ForbiddenView.vue'),
    meta: { title: '无权访问' }
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'not-found',
    component: () => import('@/views/NotFoundView.vue'),
    meta: { public: true, title: '页面不存在' }
  }
]

const router = createRouter({
  history: createWebHashHistory(),
  routes,
  scrollBehavior: () => ({ top: 0 })
})

router.beforeEach(async (to) => {
  const store = useUserStore()
  document.title = to.meta?.title ? `${to.meta.title} · ${PRODUCT_NAME}` : PRODUCT_NAME

  // 公开路由直接放行；已登录访问登录页 → 回首页
  if (to.meta?.public) {
    if (to.name === 'login' && store.isLogin) return { path: '/screen' }
    return true
  }

  if (!store.isLogin) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }

  // 首次进入加载权限点（ADR-06 §1.5）
  if (!store.loaded) {
    try {
      await store.loadPermissions()
    } catch {
      // 权限接口失败不阻断（后端仍会兜底拦截），但记录
      console.warn('[router] 权限加载失败，按最小权限渲染')
    }
  }

  // L1 路径级角色校验
  const needRoles = to.meta?.roles
  if (Array.isArray(needRoles) && needRoles.length && !needRoles.some((r) => store.roles.includes(r))) {
    return { path: '/403', query: { from: to.fullPath, need: needRoles.join(',') } }
  }

  // L2 权限点校验
  const needPerm = to.meta?.perm
  if (needPerm && !store.hasPerm(needPerm)) {
    return { path: '/403', query: { from: to.fullPath, need: needPerm } }
  }

  return true
})

/* L3 场景校验：菜单已按场景裁剪，但手输 URL 仍能直达。
 * 不拦会看到「框架齐全但内容为空」的页，用户分不清是没做还是场景不对。
 * 场景声明是异步拉的：没缓存时等一次拉取再判，避免首次手输 URL 被误拦；
 * 真正的边界在后端，这层只负责不让人走进死胡同。回调必须是 async，否则 await 是语法错误。 */
router.beforeEach(async (to) => {
  const pageKey = to.meta?.page
  const needAbility = to.meta?.ability
  if (!pageKey && !needAbility) return true
  const scene = useSceneUi()
  if (!scene.sceneId.value) {
    /* 首次进入必须等场景声明到位再判，否则手输 URL 会在 refresh 完成前被放行，
     * 出现「医院场景下仍能进校园专属页」的越界。 */
    await scene.refresh()
  }
  /* 不匹配时先强制刷新一次场景声明再判。
   *
   * 为什么不能只判一次：运维切了场景（campus → enterprise）之后，
   * 前端手里的声明还是旧的，用户点企业页会一直看到 403，除非手动刷新整个页面。
   * 强制拉一次的成本是每页最多一次 /scene/current 请求，
   * 而误判的代价是「功能明明做了，用户以为没做」。 */
  if (pageKey && !scene.allowsPage(pageKey)) {
    await scene.refresh(true).catch(() => {})
    if (!scene.allowsPage(pageKey)) {
      return { path: '/403', query: { from: to.fullPath, need: `场景启用：${pageKey}` } }
    }
  }
  if (needAbility && !scene.allowsAbility(needAbility)) {
    await scene.refresh(true).catch(() => {})
    if (!scene.allowsAbility(needAbility)) {
      return { path: '/403', query: { from: to.fullPath, need: `场景能力：${needAbility}` } }
    }
  }
  return true
})

export default router
