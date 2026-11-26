import { createHash } from 'node:crypto'

/** 站点文档节点构造：产物是工作台 schemaVersion 1 节点，ID 由作用域与序号确定，重复生成结果稳定 */
let scope = 'root'
let counter = 0

export function beginScope(name) {
  scope = name
  counter = 0
}

export function stableId(key) {
  return `yo-${createHash('sha1').update(key).digest('hex').slice(0, 16)}`
}

const TYPES = { img: 'image', a: 'link', p: 'text', h1: 'heading', h2: 'heading', h3: 'heading', h4: 'heading' }

/**
 * h('div', { c: 'cls-a cls-b', s: {...内联样式}, r: {tablet, mobile}, href: '...' }, ...子节点或文本)
 * 单个文本子节点写入 text；文本与元素混排时文本包成 span
 */
export function h(tag, props = {}, ...kids) {
  const { c, s, r, ...attrs } = props
  const flat = kids.flat(Infinity).filter(kid => kid !== null && kid !== undefined && kid !== false)
  const node = {
    id: stableId(`${scope}:${counter++}`),
    type: TYPES[tag] ?? tag,
    tag,
    attributes: { ...(c ? { class: c } : {}), ...attrs },
    styles: s ?? {},
    children: [],
  }
  if (r) {
    node.responsive = r
  }
  if (flat.length === 1 && typeof flat[0] === 'string') {
    node.text = flat[0]
    return node
  }
  node.children = flat.map(kid => (typeof kid === 'string' ? h('span', {}, kid) : kid))
  return node
}

export const aria = { 'aria-hidden': 'true' }
