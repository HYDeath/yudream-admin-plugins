/**
 * 站点增强层：工作台文档不含脚本，滚动进场、计数、复制与窗口拖动由主题远程模块按 data-yo-* 标记
 * 挂到公开站渲染根上（文档本体或 Shadow DOM）。标记未命中或本模块未运行时，页面仍完整可读。
 */
const EASE = 'cubic-bezier(.16, 1, .3, 1)'
const reduced = () => window.matchMedia('(prefers-reduced-motion: reduce)').matches

const roots = new Set<ShadowRoot>()
const rootObservers = new Map<Node, MutationObserver>()
let rescanQueued = false

// ---------- 进场 ----------
const revealObserver = new IntersectionObserver((entries) => {
  entries.forEach((entry) => {
    if (!entry.isIntersecting) {
      return
    }
    revealObserver.unobserve(entry.target)
    const element = entry.target as HTMLElement
    const siblings = element.parentElement ? [...element.parentElement.children] : []
    const delay = Math.min(siblings.indexOf(element), 3) * 50
    element.animate([
      { opacity: 0, transform: 'translateY(16px)' },
      { opacity: 1, transform: 'none' },
    ], { duration: 420, delay, easing: EASE, fill: 'backwards' })
    element.style.opacity = ''
  })
}, { threshold: 0.12, rootMargin: '0px 0px -6% 0px' })

function bindReveal(element: HTMLElement) {
  element.style.opacity = '0'
  revealObserver.observe(element)
}

// ---------- 计数 ----------
const countObserver = new IntersectionObserver((entries) => {
  entries.forEach((entry) => {
    if (!entry.isIntersecting) {
      return
    }
    countObserver.unobserve(entry.target)
    const element = entry.target as HTMLElement
    const match = (element.textContent ?? '').trim().match(/^(\d+)(.*)$/)
    if (!match) {
      return
    }
    const target = Number(match[1])
    const suffix = match[2] ?? ''
    const started = performance.now()
    const step = (now: number) => {
      const t = Math.min((now - started) / 1500, 1)
      element.textContent = `${Math.round(target * (1 - (1 - t) ** 4))}${suffix}`
      if (t < 1) {
        requestAnimationFrame(step)
      }
    }
    requestAnimationFrame(step)
  })
}, { threshold: 0.4 })

// ---------- 其余交互 ----------
function bindCopy(element: HTMLElement) {
  element.addEventListener('click', () => {
    const value = element.dataset.yoCopy ?? ''
    const original = element.textContent
    void navigator.clipboard?.writeText(value).then(() => {
      element.textContent = '已复制'
      window.setTimeout(() => {
        element.textContent = original
      }, 1600)
    })
  })
}

function bindClock(element: HTMLElement) {
  const tick = () => {
    if (!element.isConnected) {
      window.clearInterval(timer)
      return
    }
    element.textContent = new Date().toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })
  }
  const timer = window.setInterval(tick, 10000)
  tick()
}

function bindDrag(element: HTMLElement) {
  const parent = element.parentElement
  if (!parent) {
    return
  }
  element.addEventListener('pointerdown', (event) => {
    const bounds = parent.getBoundingClientRect()
    const rect = element.getBoundingClientRect()
    const grabX = event.clientX - rect.left
    const grabY = event.clientY - rect.top
    element.setPointerCapture(event.pointerId)
    element.style.zIndex = String(Date.now() % 100000)
    element.style.cursor = 'grabbing'
    const move = (next: PointerEvent) => {
      const left = Math.min(bounds.width - rect.width, Math.max(0, next.clientX - bounds.left - grabX))
      const top = Math.min(bounds.height - rect.height, Math.max(0, next.clientY - bounds.top - grabY))
      element.style.left = `${left}px`
      element.style.top = `${top}px`
    }
    const up = () => {
      element.style.cursor = ''
      element.removeEventListener('pointermove', move)
      element.removeEventListener('pointerup', up)
    }
    element.addEventListener('pointermove', move)
    element.addEventListener('pointerup', up)
  })
}

// ---------- 扫描 ----------
function once<T extends HTMLElement>(root: ParentNode, selector: string, bind: (element: T) => void) {
  root.querySelectorAll<T>(selector).forEach((element) => {
    const key = `${selector}` as const
    const marks = marked.get(element) ?? new Set<string>()
    if (marks.has(key)) {
      return
    }
    marks.add(key)
    marked.set(element, marks)
    bind(element)
  })
}

const marked = new WeakMap<Element, Set<string>>()

function enhance(root: ParentNode) {
  const motion = !reduced()
  once(root, '[data-yo-copy]', bindCopy)
  once(root, '[data-yo-clock]', bindClock)
  once(root, '[data-yo-drag]', bindDrag)
  if (!motion) {
    // 系统要求减少动态效果时，首屏分层图停在初始位置
    root.querySelectorAll<HTMLElement>('.float-island, .star, .cloud').forEach((element) => {
      element.style.animation = 'none'
    })
    return
  }
  once<HTMLElement>(root, '[data-yo-reveal]', bindReveal)
  once<HTMLElement>(root, '[data-yo-count]', element => countObserver.observe(element))
}

function collectRoots() {
  document.querySelectorAll('*').forEach((element) => {
    if (element.shadowRoot && !roots.has(element.shadowRoot)) {
      roots.add(element.shadowRoot)
      watchRoot(element.shadowRoot)
    }
  })
}

function rescan() {
  if (rescanQueued) {
    return
  }
  rescanQueued = true
  requestAnimationFrame(() => {
    rescanQueued = false
    collectRoots()
    enhance(document)
    roots.forEach((root) => {
      if (root.host.isConnected) {
        enhance(root)
      }
      else {
        rootObservers.get(root)?.disconnect()
        rootObservers.delete(root)
        roots.delete(root)
      }
    })
  })
}

function watchRoot(root: Node) {
  const observer = new MutationObserver(rescan)
  observer.observe(root, { childList: true, subtree: true })
  rootObservers.set(root, observer)
}

export function installEnhancer() {
  watchRoot(document.body)
  rescan()
}

export function disposeEnhancer() {
  rootObservers.forEach(observer => observer.disconnect())
  rootObservers.clear()
  roots.clear()
}
