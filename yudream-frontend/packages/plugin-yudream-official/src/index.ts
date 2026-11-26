import { defineYuDreamPlugin } from '@yudream/plugin-sdk'
import { disposeEnhancer, installEnhancer } from './enhance'
import 'virtual:uno.css'

/**
 * YuDream 官网主题的前端入口：站点主体由 site-preset.json 与 media 静态资产表达（随插件分发，
 * 经网站工作台导入发布，已有站点不被覆盖）。本模块只在主题激活期间运行，为站点补上文档不能
 * 携带的滚动动效与交互；dispose 时全部回收。
 */
export default defineYuDreamPlugin({
  install: installEnhancer,
  dispose: disposeEnhancer,
})
