/*
  ══════════════════════════════════════════════════════
    清 江 铁 路  1 2 3 0 6    QINGJIANG RAILWAY
  ══════════════════════════════════════════════════════
*/
import { Alova } from '@/utils/http/alova/index';

export interface CaptchaConfig {
  /** 后端是否已配置并启用人机验证 */
  enabled: boolean;
  provider: string;
  siteKey: string;
  prompt: string;
  expiresIn: number;
}

/**
 * 探测 hCaptcha 是否启用。
 * 未在后端配置 siteKey/secret 时接口返回 503，这里降级为 enabled=false，页面不渲染验证组件。
 */
export async function getCaptchaConfig(): Promise<CaptchaConfig> {
  try {
    const res: any = await Alova.Get('/captcha', {
      meta: { isReturnNativeResponse: true },
    });
    if (res && res.code === 200 && res.result) {
      return {
        enabled: true,
        provider: res.result.provider || 'hcaptcha',
        siteKey: res.result.siteKey || '',
        prompt: res.result.prompt || '',
        expiresIn: res.result.expiresIn || 0,
      };
    }
  } catch {
    /* 503 / 网络异常均按未启用处理 */
  }
  return { enabled: false, provider: '', siteKey: '', prompt: '', expiresIn: 0 };
}

/**
 * 用 hCaptcha 前端回调拿到的 response 换取后端内部门禁 token。
 * 后续受保护请求需在 x-captcha 请求头携带该 token。
 */
export async function verifyCaptcha(response: string): Promise<string> {
  const res: any = await Alova.Post(
    '/captcha/verify',
    { response },
    { meta: { isReturnNativeResponse: true } },
  );
  if (res && res.code === 200 && res.result?.token) return res.result.token;
  throw new Error(res?.message || '人机验证失败，请重试');
}
