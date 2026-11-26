declare module '*.css?inline' {
  const content: string
  export default content
}
declare module '*.css'

declare global {
  /** 极验 4.0 前端 SDK 由页面按需注入的实例。 */
  interface GeeTestCaptchaInstance {
    appendTo: (target: string | HTMLElement) => void
    getValidate: () => {
      lot_number?: string
      captcha_output?: string
      pass_token?: string
      gen_time?: string
    } | false
    onReady?: (callback: () => void) => void
    onSuccess?: (callback: () => void) => void
    onError?: (callback: (error: unknown) => void) => void
    onClose?: (callback: () => void) => void
    showCaptcha?: () => void
    reset?: () => void
    destroy?: () => void
  }

  interface Window {
    initGeetest4?: (
      options: { captchaId: string, product?: string, language?: string },
      callback: (captcha: GeeTestCaptchaInstance) => void,
    ) => void
  }
}

export {}
