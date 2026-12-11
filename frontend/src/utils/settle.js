// 单区块取数的失败隔离。
//
// 为什么要有它：推荐页三条数据来自三个不同服务，管理员账号在「同学」
// （/users/me/classmates）这条必然 404——没有学生档案。三条请求共用一个
// try 时，这一条失败会把已经成功的课程、社团结果一起丢弃，页面回落成
// 「当前账号没有个人推荐」，与 check-ui.mjs 里「管理员按第一个可见学生出数」
// 的约定相反（第十轮阶段 1 出口门禁的失败项）。
//
// 边界：这里只做失败隔离，不决定提示文案与是否弹窗——那属于页面语义，
// 由调用方按角色决定，避免工具层把「非学生」这类业务判断埋进通用代码。
export async function settleSection(fn) {
  try {
    const data = await fn()
    return { ok: true, data: data ?? [] }
  } catch (error) {
    return { ok: false, data: [], error }
  }
}
