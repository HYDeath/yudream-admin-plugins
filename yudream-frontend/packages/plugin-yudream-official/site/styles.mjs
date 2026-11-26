/** 主题令牌、共享样式类与关键帧，取色自 YuDream 品牌图：新月银、夜空蓝、方块紫、星芒青 */
export const tokens = {
  'background': '#050816',
  'surface': '#0c1230',
  'surface-2': '#141b45',
  'foreground': '#eaf0ff',
  'muted': '#a4b0d8',
  'border': '#2a3468',
  'accent': '#5b8cff',
  'violet': '#8b5cff',
  'cyan': '#56e6ff',
  'silver': '#cdd6ff',
  'amber': '#ffb84d',
  'pa': '#5b8cff',
  'pa-deep': '#2f3fdc',
  'radius': '20px',
  'yd-particles-z': '0',
}

const classes = []

function cls(name, styles, { tablet, mobile, ...states } = {}) {
  const item = { name, styles }
  if (tablet || mobile) {
    item.responsive = { ...(tablet ? { tablet } : {}), ...(mobile ? { mobile } : {}) }
  }
  if (Object.keys(states).length) {
    item.states = states
  }
  classes.push(item)
}

const PIXEL = '\'Cubic 11\', monospace'

// ---------- 基础 ----------
cls('site', { 'position': 'relative', 'overflow': 'clip', 'background': 'var(--background)', 'color': 'var(--foreground)', 'line-height': '1.7' })
cls('wrap', { 'position': 'relative', 'width': 'min(100%, 1240px)', 'margin': '0 auto', 'padding': '0 28px', 'z-index': '1' }, { mobile: { padding: '0 16px' } })
cls('section', { 'position': 'relative', 'padding': '96px 0' }, { tablet: { padding: '72px 0' }, mobile: { padding: '48px 0' } })
cls('h2', { 'font-family': PIXEL, 'font-size': 'clamp(30px, 4.4vw, 52px)', 'line-height': '1.2', 'font-weight': '400', 'margin': '0 0 14px', 'color': '#fff' })
cls('lead', { 'font-size': 'clamp(16px, 1.7vw, 19px)', 'color': 'var(--muted)', 'max-width': '720px', 'margin': '0' }, { mobile: { 'font-size': '15px' } })
cls('head', { 'margin-bottom': '40px' }, { mobile: { 'margin-bottom': '28px' } })
cls('grid-3', { 'display': 'grid', 'grid-template-columns': 'repeat(3, minmax(0, 1fr))', 'gap': '16px' }, { tablet: { 'grid-template-columns': 'repeat(2, minmax(0, 1fr))' }, mobile: { 'grid-template-columns': 'minmax(0, 1fr)', 'gap': '10px' } })
cls('grid-4', { 'display': 'grid', 'grid-template-columns': 'repeat(4, minmax(0, 1fr))', 'gap': '20px' }, { tablet: { 'grid-template-columns': 'repeat(2, minmax(0, 1fr))' }, mobile: { 'grid-template-columns': 'minmax(0, 1fr)' } })
cls('grid-2', { 'display': 'grid', 'grid-template-columns': 'repeat(2, minmax(0, 1fr))', 'gap': '24px' }, { mobile: { 'grid-template-columns': 'minmax(0, 1fr)' } })
cls('card', { 'position': 'relative', 'overflow': 'hidden', 'padding': '24px', 'border': '2px solid var(--border)', 'border-radius': '4px', 'background': 'var(--surface)', 'transition': 'border-color .15s linear' }, { hover: { 'border-color': 'var(--pa)' }, mobile: { 'padding': '16px' } })
cls('card-title', { 'font-size': '18px', 'font-weight': '700', 'margin': '0 0 8px', 'color': '#fff' })
cls('card-text', { 'font-size': '15px', 'color': 'var(--muted)', 'margin': '0' })
cls('actions', { 'display': 'flex', 'flex-wrap': 'wrap', 'gap': '14px', 'margin-top': '32px' }, { mobile: { 'display': 'grid', 'grid-template-columns': 'repeat(2, minmax(0, 1fr))', 'gap': '10px', 'margin-top': '20px' } })
cls('btn', { 'display': 'inline-flex', 'align-items': 'center', 'justify-content': 'center', 'gap': '8px', 'min-height': '46px', 'padding': '0 22px', 'border': '2px solid var(--border)', 'border-radius': '4px', 'background': 'var(--surface-2)', 'color': '#fff', 'font-family': PIXEL, 'font-size': '15px', 'text-decoration': 'none', 'cursor': 'pointer', 'box-shadow': '0 4px 0 #000', 'transition': 'transform .08s linear, box-shadow .08s linear' }, { hover: { 'border-color': 'var(--silver)' }, active: { 'transform': 'translateY(3px)', 'box-shadow': '0 1px 0 #000' }, focus: { outline: '2px solid var(--cyan)', 'outline-offset': '3px' }, mobile: { 'width': '100%', 'padding': '0 10px', 'font-size': '14px' } })
cls('btn-primary', { 'border-color': 'var(--pa)', 'background': 'var(--pa)', 'color': '#050816' }, { hover: { 'border-color': '#fff' } })
cls('chip', { 'display': 'inline-flex', 'justify-self': 'start', 'align-items': 'center', 'padding': '4px 10px', 'border': '1px solid var(--border)', 'border-radius': '2px', 'font-size': '13px', 'color': 'var(--silver)', 'white-space': 'nowrap' })
cls('code', { 'display': 'flex', 'align-items': 'center', 'gap': '14px', 'padding': '16px 18px', 'border': '1px solid var(--border)', 'border-radius': '14px', 'background': '#040613', 'font-family': 'ui-monospace, Menlo, Consolas, monospace', 'font-size': '14px', 'color': 'var(--cyan)', 'overflow-x': 'auto' }, { mobile: { 'flex-direction': 'column', 'align-items': 'stretch', 'font-size': '13px', 'padding': '14px' } })
cls('code-text', { 'flex': '1', 'white-space': 'nowrap' }, { mobile: { 'white-space': 'normal', 'word-break': 'break-all' } })
cls('copy-btn', { 'flex': 'none', 'padding': '6px 14px', 'border': '1px solid var(--border)', 'border-radius': '8px', 'background': 'transparent', 'color': '#fff', 'font-size': '13px', 'cursor': 'pointer' }, { hover: { 'border-color': 'var(--cyan)' }, mobile: { 'min-height': '44px' } })

// ---------- 页头页脚 ----------
cls('topbar', { 'position': 'fixed', 'top': '0', 'left': '0', 'right': '0', 'z-index': '60', 'display': 'flex', 'align-items': 'center', 'gap': '20px', 'min-height': '60px', 'padding': '0 28px', 'border-bottom': '2px solid var(--border)', 'background': '#070b22' }, { tablet: { 'flex-wrap': 'wrap', 'gap': '8px', 'min-height': '56px', 'padding': '6px 16px' } })
cls('progress', { 'position': 'fixed', 'top': '0', 'left': '0', 'height': '2px', 'width': '0', 'z-index': '70', 'background': 'var(--cyan)' })
cls('brand', { 'display': 'inline-flex', 'align-items': 'center', 'gap': '10px', 'flex': 'none', 'font-family': PIXEL, 'font-size': '18px', 'color': '#fff', 'text-decoration': 'none' })
cls('brand-logo', { 'width': '40px', 'height': '40px' })
cls('menu', { 'display': 'flex', 'flex': '1', 'align-items': 'center', 'gap': '16px', 'min-width': '0' }, { tablet: { display: 'contents' } })
cls('menu-toggle', { 'display': 'none', 'min-height': '40px', 'padding': '0 14px', 'border': '2px solid var(--border)', 'border-radius': '4px', 'background': 'transparent', 'color': '#fff', 'cursor': 'pointer' }, { tablet: { 'display': 'inline-flex', 'align-items': 'center', 'order': '3' } })
cls('nav-links', { 'display': 'flex', 'flex': '1', 'align-items': 'center', 'gap': '4px', 'min-width': '0' }, { tablet: { 'display': 'none', 'order': '4', 'flex': '1 0 100%', 'flex-direction': 'column', 'align-items': 'stretch', 'max-height': 'calc(100svh - 64px)', 'overflow-y': 'auto', 'padding': '6px 0 10px' }, 'parent-expanded': { display: 'flex' } })
cls('nav-item', { position: 'relative' })
cls('nav-link', { 'display': 'block', 'padding': '8px 14px', 'border-radius': '4px', 'font-size': '15px', 'color': 'var(--silver)', 'text-decoration': 'none', 'white-space': 'nowrap' }, { hover: { color: '#fff', background: 'var(--surface-2)' }, current: { color: '#fff', background: 'var(--surface-2)' }, tablet: { 'padding': '13px 14px', 'font-size': '16px' } })
cls('nav-sub', { 'position': 'absolute', 'top': '100%', 'left': '0', 'display': 'none', 'flex-direction': 'column', 'min-width': '190px', 'padding': '6px', 'border': '2px solid var(--border)', 'border-radius': '4px', 'background': '#070b22' }, { tablet: { position: 'static', display: 'flex', border: '0', background: 'transparent', padding: '0 0 0 14px' }, 'parent-hover': { display: 'flex' }, 'parent-focus': { display: 'flex' } })
cls('nav-subitem', { 'display': 'block', 'padding': '8px 12px', 'border-radius': '2px', 'color': 'var(--silver)', 'text-decoration': 'none' }, { hover: { color: '#fff', background: 'var(--surface-2)' }, tablet: { 'padding': '13px 14px' } })
cls('nav-auth', { 'display': 'flex', 'align-items': 'center', 'gap': '8px', 'margin-left': 'auto', 'flex': 'none' }, { tablet: { order: '2' } })
cls('footer', { 'position': 'relative', 'overflow': 'hidden', 'padding': '64px 0 28px', 'border-top': '2px solid var(--border)', 'background': '#03040e' })
cls('footer-grid', { 'display': 'grid', 'grid-template-columns': '2fr 1fr 1fr', 'gap': '40px' }, { mobile: { 'grid-template-columns': 'repeat(2, minmax(0, 1fr))', 'gap': '24px' } })
cls('footer-about', {}, { mobile: { 'grid-column': '1 / -1' } })
cls('footer-title', { 'font-size': '14px', 'font-weight': '700', 'color': '#fff', 'margin': '0 0 14px' })
cls('footer-link', { 'display': 'block', 'padding': '4px 0', 'color': 'var(--muted)', 'text-decoration': 'none' }, { hover: { color: 'var(--cyan)' }, mobile: { 'padding': '8px 0' } })
cls('footer-word', { 'font-family': PIXEL, 'font-size': 'clamp(48px, 13vw, 180px)', 'line-height': '1', 'margin': '48px 0 20px', 'color': '#10163c', 'text-align': 'center' })
cls('footer-legal', { 'display': 'flex', 'flex-wrap': 'wrap', 'justify-content': 'space-between', 'gap': '8px 24px', 'font-size': '13px', 'color': 'var(--muted)' })

// ---------- 首屏 ----------
cls('hero', { 'position': 'relative', 'overflow': 'hidden', 'min-height': '100svh', 'background': '#050816' }, { tablet: { 'min-height': '0', 'display': 'flex', 'flex-direction': 'column-reverse', 'justify-content': 'flex-end', 'padding': '84px 0 32px' }, mobile: { 'padding': '76px 0 24px' } })
cls('hero-sky', { 'position': 'absolute', 'inset': '0', 'width': '100%', 'height': '100%', 'object-fit': 'cover' })
cls('hero-art', { 'position': 'absolute', 'top': '50%', 'right': 'max(2%, calc((100% - 1400px) / 2))', 'width': 'min(52vw, 86svh, 760px)', 'aspect-ratio': '1', 'transform': 'translateY(-46%)' }, { tablet: { 'position': 'relative', 'top': 'auto', 'right': 'auto', 'width': 'min(84vw, 560px)', 'margin': '12px auto 0', 'transform': 'none' }, mobile: { 'width': 'min(92vw, 52svh)' } })
cls('layer-fill', { 'position': 'absolute', 'inset': '0', 'width': '100%', 'height': '100%' })
cls('float-island', { 'animation': 'float 7s ease-in-out infinite', 'will-change': 'transform' })
cls('star', { 'position': 'absolute', 'animation': 'twinkle 3.2s steps(4) infinite', 'will-change': 'opacity' })
cls('star-main', { 'left': '44.5%', 'top': '7%', 'width': '11%' })
cls('star-a', { 'left': '70%', 'top': '16%', 'width': '5%', 'animation-delay': '-1.1s' })
cls('star-b', { 'left': '78%', 'top': '36%', 'width': '4%', 'animation-delay': '-2.2s' })
cls('cloud', { 'position': 'absolute', 'animation': 'cloud 14s ease-in-out infinite alternate', 'will-change': 'transform' })
cls('cloud-left', { 'left': '-4%', 'top': '63%', 'width': '32%' })
cls('cloud-right', { 'right': '-3%', 'top': '72%', 'width': '25%', 'animation-delay': '-6s' })
cls('hero-copy', { 'position': 'absolute', 'left': 'max(28px, calc((100% - 1184px) / 2))', 'top': '50%', 'transform': 'translateY(-50%)', 'width': 'min(560px, 44%)', 'z-index': '2' }, { tablet: { 'position': 'relative', 'left': 'auto', 'top': 'auto', 'transform': 'none', 'width': 'auto', 'padding': '0 28px' }, mobile: { 'padding': '0 16px' } })
cls('hero-title', { 'font-family': PIXEL, 'font-size': 'clamp(52px, 8.4vw, 118px)', 'line-height': '1', 'font-weight': '400', 'margin': '0 0 18px', 'color': '#fff', 'text-shadow': '0 6px 0 #2f3fdc' }, { mobile: { 'text-shadow': '0 4px 0 #2f3fdc', 'margin': '0 0 10px' } })
cls('hero-slogan', { 'font-family': PIXEL, 'font-size': 'clamp(20px, 2.6vw, 30px)', 'font-weight': '400', 'color': '#fff', 'margin': '0 0 12px' })
cls('hero-status', { 'display': 'inline-flex', 'gap': '10px', 'align-items': 'center', 'margin-top': '24px' })
cls('pulse-dot', { 'display': 'inline-block', 'width': '8px', 'height': '8px', 'border-radius': '50%', 'background': '#46f0a0' })

// ---------- 数据带与团队 ----------
cls('stats', { 'display': 'grid', 'grid-template-columns': 'repeat(4, minmax(0, 1fr))', 'gap': '2px', 'border': '2px solid var(--border)', 'border-radius': '4px', 'overflow': 'hidden', 'background': 'var(--border)' }, { mobile: { 'grid-template-columns': 'repeat(2, minmax(0, 1fr))' } })
cls('stat', { 'padding': '34px 26px', 'background': 'var(--surface)' }, { mobile: { padding: '22px 16px' } })
cls('stat-value', { 'display': 'block', 'font-family': PIXEL, 'font-size': 'clamp(32px, 4.4vw, 52px)', 'line-height': '1.1', 'font-weight': '400', 'color': '#fff' })
cls('stat-label', { 'font-size': '14px', 'color': 'var(--muted)' })
cls('manifesto', { 'font-size': 'clamp(20px, 2.6vw, 30px)', 'line-height': '1.6', 'font-weight': '600', 'margin': '0 0 40px', 'color': '#fff', 'max-width': '920px' })
cls('member', { 'display': 'inline-flex', 'gap': '14px', 'align-items': 'center', 'text-decoration': 'none', 'color': '#fff' })
cls('member-mark', { 'display': 'grid', 'place-items': 'center', 'width': '48px', 'height': '48px', 'border-radius': '14px', 'background': 'linear-gradient(135deg, var(--pa), var(--violet))', 'font-weight': '800' })

// ---------- 服务器 ----------
cls('world', { 'position': 'relative', 'overflow': 'hidden', 'background': '#0d1450' })
cls('falling', { 'position': 'absolute', 'width': '12px', 'height': '12px', 'background': 'var(--accent)', 'animation': 'fall 11s steps(40) infinite', 'opacity': '0' })
cls('section-foot', { 'margin-top': '24px' })
cls('event-time', { 'display': 'block', 'font-family': PIXEL, 'font-size': '13px', 'color': 'var(--cyan)', 'margin-bottom': '8px' })
cls('card-link', { 'display': 'block', 'text-decoration': 'none', 'color': 'inherit' })
cls('server-card', { 'display': 'flex', 'flex-direction': 'column', 'gap': '10px' })
cls('server-row', { 'display': 'flex', 'align-items': 'center', 'justify-content': 'space-between', 'gap': '12px' })
cls('online', { 'display': 'inline-flex', 'align-items': 'center', 'gap': '8px', 'font-size': '13px', 'color': '#7df5bc' })
cls('offline', { 'font-size': '13px', 'color': 'var(--muted)' })
cls('addr', { 'font-family': 'ui-monospace, Menlo, Consolas, monospace', 'color': 'var(--cyan)', 'overflow-wrap': 'anywhere' })
cls('empty', { 'grid-column': '1 / -1', 'padding': '34px', 'border': '1px dashed var(--border)', 'border-radius': 'var(--radius)', 'text-align': 'center', 'color': 'var(--muted)' })
cls('steps', { 'display': 'grid', 'grid-template-columns': 'repeat(3, minmax(0, 1fr))', 'gap': '20px', 'margin-top': '24px' }, { mobile: { 'grid-template-columns': 'minmax(0, 1fr)', 'gap': '10px' } })

// ---------- 产品堆叠 ----------
cls('stack-card', { 'display': 'grid', 'grid-template-columns': '5fr 6fr', 'gap': '48px', 'align-items': 'center', 'padding': '48px 0', 'border-top': '2px solid var(--border)' }, { tablet: { 'grid-template-columns': 'minmax(0, 1fr)', 'gap': '28px', 'padding': '32px 0' } })
cls('stack-name', { 'font-family': PIXEL, 'font-size': 'clamp(30px, 4vw, 46px)', 'line-height': '1.15', 'font-weight': '400', 'color': '#fff', 'margin': '0 0 12px' })
cls('feature-list', { 'display': 'flex', 'flex-wrap': 'wrap', 'gap': '8px', 'padding': '0', 'margin': '22px 0 0', 'list-style': 'none' })

// ---------- 界面模拟 ----------
cls('mock', { 'position': 'relative', 'overflow': 'hidden', 'border': '2px solid var(--border)', 'border-radius': '4px', 'background': '#090d28' })
cls('mock-bar', { 'display': 'flex', 'align-items': 'center', 'gap': '7px', 'height': '36px', 'padding': '0 14px', 'border-bottom': '1px solid rgba(205, 214, 255, .14)', 'font-size': '12px', 'color': 'var(--muted)' })
cls('mock-dot', { 'width': '10px', 'height': '10px', 'border-radius': '50%', 'background': 'var(--pa)', 'opacity': '.7' })
cls('shot', { 'display': 'block', 'width': '100%', 'height': 'auto' })
cls('desktop', { 'position': 'relative', 'height': '430px', 'overflow': 'hidden', 'border': '2px solid var(--border)', 'border-radius': '4px', 'background': '#0e5a60' }, { mobile: { height: '380px' } })
cls('win', { 'position': 'absolute', 'overflow': 'hidden', 'border': '2px solid #000', 'border-radius': '4px', 'background': '#0b1226', 'cursor': 'grab', 'touch-action': 'none' })
cls('win-body', { 'padding': '12px', 'font-size': '12px', 'color': 'var(--silver)' })
cls('term-line', { 'display': 'block', 'font-family': 'ui-monospace, Menlo, Consolas, monospace', 'font-size': '11px', 'color': '#7df5bc', 'white-space': 'nowrap' })
cls('taskbar', { 'position': 'absolute', 'left': '0', 'right': '0', 'bottom': '0', 'display': 'flex', 'justify-content': 'center', 'gap': '8px', 'padding': '8px', 'background': '#061a1f' })
cls('task-icon', { 'width': '22px', 'height': '22px', 'border-radius': '2px', 'background': 'var(--pa)' })
cls('clock', { 'position': 'absolute', 'right': '20px', 'bottom': '56px', 'font-size': '34px', 'font-weight': '800', 'color': '#fff' }, { mobile: { 'font-size': '22px', 'right': '12px', 'bottom': '52px' } })

// ---------- 生态与案例 ----------
cls('marquee', { 'display': 'flex', 'width': 'max-content', 'gap': '10px', 'margin-bottom': '10px', 'animation': 'marquee 70s linear infinite' })
cls('marquee-reverse', { 'animation': 'marquee 84s linear infinite reverse' })
cls('marquee-mask', { 'overflow': 'hidden', 'padding': '6px 0' })
cls('plugin-pill', { 'display': 'inline-flex', 'align-items': 'center', 'gap': '10px', 'padding': '10px 16px', 'border': '2px solid var(--border)', 'border-radius': '4px', 'background': 'var(--surface)', 'color': '#fff', 'white-space': 'nowrap' }, { mobile: { 'padding': '8px 12px', 'font-size': '14px' } })
cls('pill-icon', { 'display': 'block', 'width': '20px', 'height': '20px', 'flex': 'none' })
cls('case', { 'display': 'block', 'text-decoration': 'none', 'color': 'inherit', 'padding': '0' })
cls('case-img', { 'display': 'block', 'width': '100%', 'aspect-ratio': '16 / 9', 'object-fit': 'cover' })
cls('case-body', { padding: '20px' })

// ---------- 产品页 ----------
cls('page-hero', { 'position': 'relative', 'overflow': 'hidden', 'padding': '140px 0 72px' }, { mobile: { padding: '110px 0 48px' } })
cls('page-hero-grid', { 'display': 'grid', 'grid-template-columns': '5fr 6fr', 'gap': '56px', 'align-items': 'center' }, { tablet: { 'grid-template-columns': 'minmax(0, 1fr)' } })
cls('page-title', { 'font-family': PIXEL, 'font-size': 'clamp(40px, 6.4vw, 80px)', 'line-height': '1.08', 'font-weight': '400', 'margin': '0 0 18px', 'color': '#fff', 'text-shadow': '0 5px 0 var(--pa-deep)' })
cls('frame', { 'min-width': '0' })
cls('banner', { 'display': 'block', 'width': '100%', 'border': '2px solid var(--border)', 'border-radius': '4px' })
cls('layer', { 'display': 'grid', 'grid-template-columns': '190px 1fr', 'gap': '20px', 'align-items': 'center', 'padding': '16px 20px', 'margin-bottom': '8px', 'border': '2px solid var(--border)', 'border-radius': '4px', 'background': 'var(--surface)' }, { mobile: { 'grid-template-columns': 'minmax(0, 1fr)', 'gap': '4px' } })
cls('layer-name', { 'font-family': 'ui-monospace, Menlo, Consolas, monospace', 'font-weight': '700', 'color': 'var(--pa)' })
cls('product-row', { 'display': 'grid', 'grid-template-columns': '1fr auto', 'gap': '28px', 'align-items': 'center', 'padding': '28px 8px', 'border-top': '2px solid var(--border)', 'text-decoration': 'none', 'color': 'inherit' }, { hover: { background: 'var(--surface)' }, mobile: { 'grid-template-columns': 'minmax(0, 1fr)', 'gap': '8px' } })
cls('outlet', { 'position': 'relative', 'min-height': '70vh', 'padding': '110px 0 60px' }, { mobile: { 'padding': '80px 0 40px' } })

export const keyframes = [
  ['float', { '0%': { transform: 'translateY(-1.2%)' }, '50%': { transform: 'translateY(1.2%)' }, '100%': { transform: 'translateY(-1.2%)' } }],
  ['twinkle', { '0%': { opacity: '1' }, '50%': { opacity: '.45' }, '100%': { opacity: '1' } }],
  ['cloud', { from: { transform: 'translateX(-8%)' }, to: { transform: 'translateX(8%)' } }],
  ['fall', { '0%': { transform: 'translateY(-40px) rotate(0deg)', opacity: '0' }, '12%': { opacity: '.9' }, '100%': { transform: 'translateY(620px) rotate(200deg)', opacity: '0' } }],
  ['marquee', { from: { transform: 'translateX(0)' }, to: { transform: 'translateX(-50%)' } }],
].map(([name, frames]) => ({ name, frames }))

export { classes }
