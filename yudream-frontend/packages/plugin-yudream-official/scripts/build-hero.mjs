import { mkdirSync, writeFileSync } from 'node:fs'

/**
 * 生成首屏矢量分层图（public/hero/*.svg）。每层是一张静态 SVG，由页面用 CSS transform 移动，
 * 浏览器只需光栅化一次，动画走合成器，低端手机也不掉帧。形状用确定性噪声生成，重复构建结果一致。
 */
const dir = new URL('../public/hero/', import.meta.url)
mkdirSync(dir, { recursive: true })

const hash = (x, z) => {
  const value = Math.sin(x * 127.1 + z * 311.7) * 43758.5453
  return value - Math.floor(value)
}
const noise = (x, z) => {
  const ix = Math.floor(x)
  const iz = Math.floor(z)
  const u = (x - ix) ** 2 * (3 - 2 * (x - ix))
  const v = (z - iz) ** 2 * (3 - 2 * (z - iz))
  const a = hash(ix, iz) * (1 - u) + hash(ix + 1, iz) * u
  const b = hash(ix, iz + 1) * (1 - u) + hash(ix + 1, iz + 1) * u
  return a * (1 - v) + b * v
}
const n = value => Math.round(value * 10) / 10
const write = (name, size, body) => writeFileSync(new URL(name, dir), `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${size[0]} ${size[1]}" shape-rendering="geometricPrecision">${body}</svg>\n`)

// ---------- 等轴投影 ----------
const S = 19
const OX = 500
const OY = 610
const iso = (x, y, z) => [OX + (x - z) * S * 0.866, OY + (x + z) * S * 0.5 - y * S]
const poly = points => `M${points.map(p => `${n(p[0])} ${n(p[1])}`).join('L')}Z`

/** 连续同色的面并成一条 path，保持绘制顺序的同时压缩体积 */
function painter() {
  const out = []
  let fill = ''
  let d = ''
  const flush = () => {
    if (d) {
      out.push(`<path fill="${fill}" d="${d}"/>`)
    }
    d = ''
  }
  return {
    add(color, shape) {
      if (color !== fill) {
        flush()
        fill = color
      }
      d += shape
    },
    done() {
      flush()
      return out.join('')
    },
  }
}

// ---------- 方块岛 ----------
const TOP = ['#7fb4ff', '#9ccaff', '#b9dcff', '#dcefff']
const LEFT = ['#4f82ff', '#3f5fe8', '#3b45d6', '#5a3be6', '#6a3cf0', '#4a28c4']
const RIGHT = ['#2f55d0', '#2a3fb8', '#2a30a8', '#3f26b4', '#4a28c4', '#321c94']

const columns = new Map()
const key = (x, z) => `${x},${z}`
for (let x = -12; x <= 12; x++) {
  for (let z = -12; z <= 12; z++) {
    const d = (Math.abs(x) ** 2.8 + Math.abs(z) ** 2.8) ** (1 / 2.8) + (noise(x * 0.34 + 4, z * 0.34) - 0.5) * 2.4
    if (d > 10) {
      continue
    }
    const top = d < 5 ? 2 : d < 7.2 + noise(x * 0.42, z * 0.42 + 7) * 1.6 ? 1 : 0
    const bottom = -Math.round(2 + (10 - d) * 1.9 + (noise(x * 0.55 + 9, z * 0.55) - 0.5) * 5)
    columns.set(key(x, z), { top, bottom })
  }
}
const solid = (x, y, z) => {
  const column = columns.get(key(x, z))
  return !!column && y >= column.bottom && y <= column.top
}
const cubes = []
columns.forEach(({ top, bottom }, id) => {
  const [x, z] = id.split(',').map(Number)
  for (let y = bottom; y <= top; y++) {
    if (!solid(x, y + 1, z) || !solid(x + 1, y, z) || !solid(x, y, z + 1)) {
      cubes.push([x, y, z])
    }
  }
})
cubes.sort((a, b) => a[0] + a[1] + a[2] - b[0] - b[1] - b[2])

const paint = painter()
cubes.forEach(([x, y, z]) => {
  const depth = Math.min(LEFT.length - 1, Math.max(0, Math.floor((2 - y) / 3.2)))
  if (!solid(x, y, z + 1)) {
    paint.add(LEFT[depth], poly([iso(x, y + 1, z + 1), iso(x + 1, y + 1, z + 1), iso(x + 1, y, z + 1), iso(x, y, z + 1)]))
  }
  if (!solid(x + 1, y, z)) {
    paint.add(RIGHT[depth], poly([iso(x + 1, y + 1, z + 1), iso(x + 1, y + 1, z), iso(x + 1, y, z), iso(x + 1, y, z + 1)]))
  }
  if (!solid(x, y + 1, z)) {
    paint.add(TOP[Math.min(3, Math.floor(noise(x * 0.8 + 1, z * 0.8) * 4))], poly([iso(x, y + 1, z), iso(x + 1, y + 1, z), iso(x + 1, y + 1, z + 1), iso(x, y + 1, z + 1)]))
  }
})

// ---------- 水晶城 ----------
let seed = 1
function prism(p, cx, cz, half, y0, y1) {
  const a = cx - half
  const b = cx + half
  const c = cz - half
  const d = cz + half
  p.add('#3a6df0', poly([iso(a, y1, d), iso(b, y1, d), iso(b, y0, d), iso(a, y0, d)]))
  p.add('#2747c4', poly([iso(b, y1, d), iso(b, y1, c), iso(b, y0, c), iso(b, y0, d)]))
  p.add('#7fb4ff', poly([iso(a, y1, c), iso(b, y1, c), iso(b, y1, d), iso(a, y1, d)]))
  const rows = Math.floor((y1 - y0) * 1.4)
  const cols = Math.max(2, Math.floor(half * 3))
  for (let row = 0; row < rows; row++) {
    const yA = y0 + 0.28 + (row / rows) * (y1 - y0 - 0.2)
    const yB = yA + 0.34
    for (let col = 0; col < cols; col++) {
      const t0 = (col + 0.22) / cols
      const t1 = (col + 0.78) / cols
      const lit = hash(seed++, row)
      if (lit > 0.32) {
        const color = lit > 0.84 ? '#ffffff' : '#8cf2ff'
        const x0 = a + (b - a) * t0
        const x1 = a + (b - a) * t1
        p.add(color, poly([iso(x0, yB, d), iso(x1, yB, d), iso(x1, yA, d), iso(x0, yA, d)]))
      }
      if (hash(seed++, col) > 0.45) {
        const z0 = d - (d - c) * t0
        const z1 = d - (d - c) * t1
        p.add('#62d8ff', poly([iso(b, yB, z0), iso(b, yB, z1), iso(b, yA, z1), iso(b, yA, z0)]))
      }
    }
  }
}
function spire(p, cx, cz, half, y0, height) {
  const tip = iso(cx, y0 + height, cz)
  p.add('#bfe9ff', poly([tip, iso(cx - half, y0, cz + half), iso(cx + half, y0, cz + half)]))
  p.add('#62b8f0', poly([tip, iso(cx + half, y0, cz + half), iso(cx + half, y0, cz - half)]))
}
function tower(p, cx, cz, half, height, tip) {
  let y = 3
  let current = half
  ;[0.5, 0.32, 0.18].forEach((share) => {
    prism(p, cx, cz, current, y, y + height * share)
    y += height * share
    current *= 0.74
  })
  spire(p, cx, cz, current * 1.05, y, tip)
}
;[[-2.5, -2.5, 1.2, 8, 2.6], [-3.4, 0.6, 1, 6, 2.2], [0.6, -3.4, 1, 6.6, 2.4], [0, 0, 1.8, 12, 6], [3.2, -0.8, 0.9, 4.4, 2], [-0.8, 3.2, 0.9, 4, 2], [2.6, 2.6, 0.8, 3, 1.6]]
  .sort((a, b) => a[0] + a[1] - b[0] - b[1])
  .forEach(([x, z, half, height, tip]) => tower(paint, x, z, half, height, tip))
write('island.svg', [1000, 1000], paint.done())

// ---------- 新月 ----------
const R = 420
const r = 362
const cx = 66
const cy = -50
const d = Math.hypot(cx, cy)
const a = (R * R - r * r + d * d) / (2 * d)
const h = Math.sqrt(R * R - a * a)
const ux = cx / d
const uy = cy / d
const p1 = [a * ux - h * uy + 480, a * uy + h * ux + 500]
const p2 = [a * ux + h * uy + 480, a * uy - h * ux + 500]
const crescent = `M${n(p1[0])} ${n(p1[1])}A${R} ${R} 0 1 1 ${n(p2[0])} ${n(p2[1])}A${r} ${r} 0 1 0 ${n(p1[0])} ${n(p1[1])}Z`
write('moon.svg', [1000, 1000], `<path fill="#3a30c8" d="${crescent}" transform="translate(-24 16)"/><path fill="#dfe4fa" d="${crescent}"/>`)

// ---------- 方块云 ----------
function cloud(index, width) {
  const size = 34
  let body = ''
  for (let i = 0; i < width; i++) {
    const edge = Math.min(i, width - 1 - i)
    const stack = Math.min(3, 1 + edge + (hash(i, index) > 0.5 ? 1 : 0))
    for (let row = 0; row < stack; row++) {
      body += `<rect x="${i * size}" y="${(3 - row) * size}" width="${size + 0.5}" height="${size + 0.5}" fill="${row === 0 ? '#c9c0f5' : '#efecff'}" shape-rendering="crispEdges"/>`
    }
  }
  return [[width * size, 4 * size], body]
}
write('cloud-a.svg', ...cloud(1, 9))
write('cloud-b.svg', ...cloud(2, 7))

// ---------- 四角星 ----------
write('star.svg', [100, 100], '<path fill="#8cf2ff" d="M50 0Q54 46 100 50Q54 54 50 100Q46 54 0 50Q46 46 50 0Z"/><path fill="#fff" d="M50 24Q52 48 76 50Q52 52 50 76Q48 52 24 50Q48 48 50 24Z"/>')

// ---------- 夜空：底部按方块阶梯过渡 ----------
let sky = '<rect width="1600" height="900" fill="#050816"/>'
const bands = ['#07103a', '#0b1a66', '#12249a']
bands.forEach((color, band) => {
  for (let i = 0; i < 40; i++) {
    const top = 560 + band * 90 + Math.round(hash(i, band) * 3) * 40
    sky += `<rect x="${i * 40}" y="${top}" width="41" height="${900 - top}" fill="${color}"/>`
  }
})
for (let i = 0; i < 110; i++) {
  const size = hash(i, 4) > 0.8 ? 4 : 2
  sky += `<rect x="${Math.round(hash(i, 5) * 1600)}" y="${Math.round(hash(i, 9) * 620)}" width="${size}" height="${size}" fill="#cfe0ff" opacity="${n(0.35 + hash(i, 2) * 0.6)}"/>`
}
write('sky.svg', [1600, 900], sky)
