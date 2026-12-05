/*
 * ══════════════════════════════════════════════════════
 *   清 江 铁 路  1 2 3 0 6    QINGJIANG RAILWAY
 *   版权所有，仿冒必究    All Rights Reserved
 * ══════════════════════════════════════════════════════
 */
import { Alova } from '@/utils/http/alova/index';

/**
 * @description: 获取用户信息
 */
export function getUserInfo() {
  return Alova.Get<InResult>('/accounts/me', {
    meta: {
      isReturnNativeResponse: true,
    },
  });
}

/**
 * @description: 用户登录
 * @param captchaToken 后端内部门禁 token（hCaptcha 启用时必传，未启用可不传）
 */
export function login(params: { username: string; password: string; captchaToken?: string }) {
  return Alova.Post(
    '/accounts/login',
    {
      username: params?.username,
      password: params?.password,
    },
    {
      meta: {
        isReturnNativeResponse: true,
      },
      headers: params?.captchaToken ? { 'x-captcha': params.captchaToken } : {},
    }
  );
}

/**
 * @description: 用户修改密码
 */
export function changePassword(params, uid) {
  return Alova.Post(`/user/u${uid}/changepw`, { params });
}

/**
 * @description: 用户登出
 */
export function logout(params) {
  return Alova.Post('/login/logout', {
    params,
  });
}
