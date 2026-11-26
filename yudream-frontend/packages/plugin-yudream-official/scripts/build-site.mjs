import { writeFileSync } from 'node:fs'
import { stableId } from '../site/dsl.mjs'
import { footer, header, pages } from '../site/pages.mjs'
import { classes, keyframes, tokens } from '../site/styles.mjs'

/**
 * 生成 public/site-preset.json（工作台便携包）。源码在 site/，产物随插件分发；
 * 已导入的站点由管理员在工作台维护，重新生成只影响尚无站点工作区的安装。
 */
const ASSET = '/api/platform/plugins/yudream-official/assets'
const fontId = stableId('asset:cubic-11')

const assets = [
  { id: fontId, name: 'fonts/cubic-11.woff2', url: `${ASSET}/fonts/cubic-11.woff2`, mimeType: 'font/woff2', kind: 'font' },
  { id: stableId('asset:logo'), name: 'brand/logo.webp', url: `${ASSET}/brand/logo.webp`, mimeType: 'image/webp', kind: 'image' },
  { id: stableId('asset:banner'), name: 'brand/ymcl-banner.webp', url: `${ASSET}/brand/ymcl-banner.webp`, mimeType: 'image/webp', kind: 'image' },
  { id: stableId('asset:admin'), name: 'showcase/admin.webp', url: `${ASSET}/showcase/admin.webp`, mimeType: 'image/webp', kind: 'image' },
  { id: stableId('asset:swust'), name: 'showcase/swustmc.webp', url: `${ASSET}/showcase/swustmc.webp`, mimeType: 'image/webp', kind: 'image' },
  { id: stableId('asset:taru'), name: 'showcase/taru-mc.webp', url: `${ASSET}/showcase/taru-mc.webp`, mimeType: 'image/webp', kind: 'image' },
]

const text = (key, label, defaultValue, type = 'text') => ({ key, label, type, defaultValue })
const list = (key, label, itemFields, defaultValue) => ({ key, label, type: 'list', itemFields, defaultValue })

const content = {
  sections: [
    {
      code: 'brand',
      title: '品牌',
      description: '页头与页脚的品牌文字。',
      fields: [text('brandName', '品牌名', 'YuDream'), text('footerText', '页脚介绍', '写工具，也开服务器。', 'textarea')],
    },
    {
      code: 'home-hero',
      title: '首页首屏',
      description: '首屏标题文案。',
      fields: [
        text('heroTitle', '主标题', 'YuDream'),
        text('heroSlogan', '标语', '我们写工具，也开服务器。'),
        text('heroText', '介绍', '一支做开源工具的团队，维护管理平台、启动器与服务器面板，也运营自己的 Minecraft 世界。', 'textarea'),
      ],
    },
    {
      code: 'home-stats',
      title: '首页数据',
      description: '数值以数字开头时会有滚动计数动画。',
      fields: [list('stats', '数据项', [text('value', '数值', ''), text('label', '说明', '')], [
        { value: '3', label: '开源产品' },
        { value: '40+', label: '官方插件' },
        { value: '18', label: '平台能力' },
        { value: '2', label: '高校社团落地' },
      ])],
    },
    {
      code: 'home-team',
      title: '团队介绍',
      description: '团队宣言与三张要点卡片。',
      fields: [
        text('teamManifesto', '团队宣言', '我们做开源工具，也运营 Minecraft 世界。管理平台、启动器、服务器面板，从后台到玩家桌面，是我们一起维护的一整套东西。', 'textarea'),
        list('teamItems', '要点', [text('title', '标题', ''), text('text', '描述', '', 'textarea')], [
          { title: '开源优先', text: '核心产品的源代码公开在 GitHub，问题与改动都在公开仓库里进行。' },
          { title: '插件化', text: '业务能力以插件交付，平台核心保持稳定，功能可以按需启用。' },
          { title: '一整套', text: '平台承载业务，启动器连接玩家，面板管理服务器，三个产品互相配合。' },
        ]),
      ],
    },
    {
      code: 'home-join',
      title: '加入服务器',
      description: '服务器列表来自 minecraft-server 插件，这里维护加入步骤。',
      fields: [list('joinSteps', '步骤', [text('title', '标题', ''), text('text', '描述', '', 'textarea')], [
        { title: '下载 YMCL', text: '安装启动器，游戏版本和整合包会自动对齐。' },
        { title: '登录账户', text: '使用站点账户或外置登录进入游戏。' },
        { title: '进入世界', text: '复制上方服务器地址，加入后就能开始。' },
      ])],
    },
    {
      code: 'home-showcase',
      title: '落地案例',
      description: '首页案例卡片。',
      fields: [list('showcases', '案例', [text('title', '名称', ''), text('text', '说明', '', 'textarea'), text('image', '截图', '', 'image'), text('url', '链接', '', 'link')], [
        { title: '西南科技大学 Minecraft 星空社', text: '公开站覆盖首页、服务器、活动平台、百科、大事记、插件市场与知识库。', image: `${ASSET}/showcase/swustmc.webp`, url: 'https://www.swustmc.cn/site' },
        { title: '塔里木大学胡杨方块社', text: '同样基于 YuDream Admin 宿主与官方插件搭建的社团官网。', image: `${ASSET}/showcase/taru-mc.webp`, url: 'https://hall.mc.taru.xj.cn/site' },
      ])],
    },
  ],
  values: {},
}

const navigation = {
  appendAuto: true,
  items: [
    { id: 'nav-home', label: '首页', url: '/site' },
    {
      id: 'nav-products',
      label: '产品',
      url: '/site/products',
      children: [
        { id: 'nav-admin', label: 'YuDream Admin', url: '/site/products/yudream-admin' },
        { id: 'nav-ymcl', label: 'YMCL', url: '/site/products/ymcl' },
        { id: 'nav-ypanel', label: 'YPanel', url: '/site/products/ypanel' },
      ],
    },
  ],
}

const publicSkin = {
  chrome: true,
  dark: true,
  background: '#050816',
  surface: '#0c1230',
  text: '#eaf0ff',
  muted: '#a4b0d8',
  border: '#2a3468',
  primary: '#5b8cff',
  primaryText: '#ffffff',
  classes: { panel: 'card', button: 'btn' },
}

const document = {
  schemaVersion: 1,
  id: 'yudream-official-site',
  name: 'YuDream 官网',
  theme: {
    tokens,
    header: header(),
    footer: footer(),
    classes,
    fonts: [{ family: 'Cubic 11', assetId: fontId, weight: '400' }],
    keyframes,
  },
  pages: pages(),
  assets,
  features: { navigation, publicSkin, content },
}

const preset = { studioPackage: { type: 'yudream-site-package', version: 1, kind: 'site', document, assets: [] } }
const target = new URL('../public/site-preset.json', import.meta.url)
writeFileSync(target, `${JSON.stringify(preset)}\n`)

let nodes = 0
const count = list => list.forEach((node) => {
  nodes++
  count(node.children)
})
count(document.theme.header)
count(document.theme.footer)
document.pages.forEach(page => count(page.root))
console.log(`site-preset.json：${document.pages.length} 页，${nodes} 节点，${classes.length} 样式类`)
