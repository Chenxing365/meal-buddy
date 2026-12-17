/**
 * src/utils/auth.ts
 *
 * 演示环境自动登录：打开页面即进入预设账号登录态（免输密码）。
 *
 * - 已有有效 token 时保持当前账号，不覆盖用户手动登录的账号；
 * - 用户主动退出后不再自动登录，直到下次手动登录；
 * - 手动登录/退出与在途自动登录并发时，以用户操作为准；
 * - 预设账号可通过构建环境变量 VITE_DEMO_USERNAME / VITE_DEMO_PASSWORD 配置。
 *
 * ⚠️ 演示专用：账号口令会随前端产物下发，任何人可在 JS 中找到。
 *    正式环境请删除 App.vue 中的 onLaunch 调用与 DEMO_ACCOUNT 常量。
 */
import { requestLogin, getUserInfo } from '@/api/user'
import {
  getToken,
  clearToken,
  setToken,
  getAuthEpoch,
  isLoggedOut
} from '@/utils/request'

/** 预设演示账号（普通用户），可通过构建环境变量 VITE_DEMO_USERNAME / VITE_DEMO_PASSWORD 覆盖 */
const DEMO_ACCOUNT = {
  username: import.meta.env.VITE_DEMO_USERNAME ?? 'demo_buyer',
  password: import.meta.env.VITE_DEMO_PASSWORD ?? 'Demo@123456'
}

/**
 * 确保处于登录态：
 * 1. 已有 token 时先校验有效性（调 /api/user/info），有效则保留当前账号；
 * 2. token 失效则清除，除非用户主动退出，否则用预设账号登录一次并写入 storage；
 * 3. 任意异步返回后若会话版本号变化（期间发生手动登录/退出），丢弃自动登录结果。
 */
export async function autoLogin(): Promise<void> {
  const startEpoch = getAuthEpoch()

  if (getToken()) {
    try {
      const res = await getUserInfo({ showError: false })
      if (startEpoch !== getAuthEpoch()) return
      if (res.success && res.data) return
    } catch {
      // 校验失败，走清理/重新登录分支
      if (startEpoch !== getAuthEpoch()) return
    }
    clearToken()
  }

  if (startEpoch !== getAuthEpoch()) return
  if (isLoggedOut()) return
  if (!DEMO_ACCOUNT.username || !DEMO_ACCOUNT.password) return

  try {
    const res = await requestLogin(DEMO_ACCOUNT)
    // 期间用户已手动登录/退出，不得用预设账号覆盖
    if (startEpoch !== getAuthEpoch()) return
    if (res.success && res.data?.accessToken) {
      setToken(res.data.accessToken)
    }
  } catch (e) {
    console.warn('[auth] 自动登录失败，请手动登录:', (e as Error)?.message)
  }
}
