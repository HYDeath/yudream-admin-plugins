import { aria, beginScope, h } from './dsl.mjs'

const ASSET = '/api/platform/plugins/yudream-official/assets'
const HERO = `${ASSET}/hero`

// ---------- 公共片段 ----------
const link = (text, href, c = 'btn', external = false) => h('a', { c, href, ...(external ? { target: '_blank', rel: 'noopener' } : {}) }, text)
const hostLink = (text, href) => h('a', { 'c': 'btn', href, 'data-yd-host-link': 'true' }, text)

function head(title, lead) {
  return h('div', { 'c': 'head', 'data-yo-reveal': '' }, h('h2', { c: 'h2' }, title), lead ? h('p', { c: 'lead' }, lead) : null)
}

function card(title, text) {
  return h('article', { 'c': 'card', 'data-yo-reveal': '' }, h('h3', { c: 'card-title' }, title), h('p', { c: 'card-text' }, text))
}

function copyLine(command) {
  return h('div', { c: 'code', 'data-yo-reveal': '' }, h('code', { c: 'code-text' }, command), h('button', { 'c': 'copy-btn', 'type': 'button', 'data-yo-copy': command }, '复制'))
}

// ---------- YPanel 桌面工作台示意：窗口可拖动 ----------
function desktopMock(interactive = false) {
  const drag = interactive ? { 'data-yo-drag': '' } : {}
  return h('div', { c: 'desktop', 'data-yo-desktop': '', ...(interactive ? {} : aria) },
    h('div', { 'c': 'clock', 'data-yo-clock': '' }, '12:00'),
    h('div', { c: 'win', s: { left: '5%', top: '8%', width: '46%' }, r: { mobile: { width: '74%' } }, ...drag }, h('div', { c: 'mock-bar' }, '容器'), h('div', { c: 'win-body' }, ['nginx · 运行中', 'mysql · 运行中', 'redis · 运行中'].map(t => h('span', { c: 'term-line' }, t)))),
    h('div', { c: 'win', s: { left: '30%', top: '46%', width: '50%' }, r: { mobile: { left: '16%', width: '78%' } }, ...drag }, h('div', { c: 'mock-bar' }, '终端'), h('div', { c: 'win-body' }, ['$ ypanel status', '节点 3 · 全部在线', 'AI 管家：等待审批 1 项'].map(t => h('span', { c: 'term-line' }, t)))),
    h('div', { c: 'taskbar' }, [1, 2, 3, 4, 5].map(() => h('i', { c: 'task-icon' }))))
}

// ---------- 页头页脚 ----------
export function header() {
  beginScope('header')
  return [
    h('div', { 'c': 'progress', 'data-yd-progress': 'scroll', ...aria }),
    h('header', { c: 'topbar' },
      h('a', { c: 'brand', href: '/site' }, h('img', { 'c': 'brand-logo', 'src': `${ASSET}/brand/logo.webp`, 'alt': '' }), h('span', { 'data-yd-content': 'brandName' }, 'YuDream')),
      h('div', { 'c': 'menu', 'data-yd-menu': 'true' },
        h('button', { 'c': 'menu-toggle', 'type': 'button', 'data-yd-menu-trigger': 'true', 'aria-label': '展开或收起导航' }, '菜单'),
        h('nav', { 'c': 'nav-links', 'aria-label': '站点导航', 'data-yd-source': 'site:navigation', 'data-yd-limit': '12', 'data-yd-submenu': 'true' },
          h('div', { 'c': 'nav-item', 'data-yd-item': 'true', 'data-yd-menu': 'true' },
            h('a', { 'c': 'nav-link', 'href': '/site', 'data-yd-href': 'url', 'data-yd-text': 'label' }, '首页'),
            h('div', { 'c': 'nav-sub', 'data-yd-each': 'children' }, h('a', { 'c': 'nav-subitem', 'href': '/site', 'data-yd-item': 'true', 'data-yd-text': 'label', 'data-yd-href': 'url' }, '子菜单'))),
        ),
      ),
      h('div', { c: 'nav-auth' },
        h('a', { 'c': 'nav-link', 'href': '/login', 'data-yd-auth': 'guest', 'data-yd-host-link': 'true' }, '登录'),
        h('a', { 'c': 'nav-link', 'href': '/', 'data-yd-auth': 'user', 'data-yd-host-link': 'true' }, '控制台'),
      ),
    ),
  ]
}

export function footer() {
  beginScope('footer')
  return [h('footer', { c: 'footer' }, h('div', { c: 'wrap' },
    h('div', { c: 'footer-grid' },
      h('div', { c: 'footer-about' }, h('p', { c: 'footer-title' }, 'YuDream'), h('p', { 'c': 'card-text', 'data-yd-content': 'footerText' }, '写工具，也开服务器。')),
      h('div', {}, h('p', { c: 'footer-title' }, '产品'), link('YuDream Admin', '/site/products/yudream-admin', 'footer-link'), link('YMCL 启动器', '/site/products/ymcl', 'footer-link'), link('YPanel', '/site/products/ypanel', 'footer-link')),
      h('div', {}, h('p', { c: 'footer-title' }, '开源'), link('GitHub', 'https://github.com/mcyudream', 'footer-link', true), link('文档', 'https://ydadocs.yudream.online/', 'footer-link', true), link('在线演示', 'https://ydashow.yudream.online/', 'footer-link', true)),
    ),
    h('div', { c: 'footer-word', ...aria }, 'YUDREAM'),
    h('div', { c: 'footer-legal' }, h('span', { 'data-yd-site': 'copyright' }, '© YuDream'), h('span', {}, '非 Minecraft 官方服务，与 Mojang 或 Microsoft 无关联。')),
  ))]
}

// ---------- 首页 ----------
const PLUGIN_ROWS = [
  [['server', 'Minecraft 服务器'], ['wiki', 'Minecraft 百科'], ['forum', '论坛'], ['shop', '积分商城'], ['timeline', '团队大事记'], ['panel', 'MC 面板'], ['skin', 'Minecraft 皮肤'], ['bot', 'AI 群聊助手'], ['news', 'MC 新闻推送'], ['activity', 'Minecraft 活动平台']],
  [['bank', '题库'], ['feedback', '问题反馈'], ['todo', '待办清单'], ['wallet', '用户钱包'], ['alipay', '支付宝支付'], ['qq', 'QQ 账号绑定'], ['automation', 'QQ 群自动化'], ['map', '体素世界地图'], ['auth', 'Minecraft 外置认证'], ['task', '项目任务']],
]

function marqueeRow(items, reverse) {
  const pills = [...items, ...items].map(([icon, name]) => h('span', { c: 'plugin-pill' }, h('img', { c: 'pill-icon', src: `${ASSET}/icons/${icon}.svg`, alt: '', loading: 'lazy' }), name))
  return h('div', { c: reverse ? 'marquee marquee-reverse' : 'marquee' }, pills)
}

function homePage() {
  beginScope('home')
  return [h('div', { c: 'site' },
    h('section', { c: 'hero' },
      h('img', { c: 'hero-sky', src: `${HERO}/sky.svg`, alt: '', ...aria }),
      h('div', { c: 'hero-art', ...aria },
        h('img', { c: 'layer-fill', src: `${HERO}/moon.svg`, alt: '' }),
        h('img', { c: 'layer-fill float-island', src: `${HERO}/island.svg`, alt: '' }),
        h('img', { c: 'star star-main', src: `${HERO}/star.svg`, alt: '' }),
        h('img', { c: 'star star-a', src: `${HERO}/star.svg`, alt: '' }),
        h('img', { c: 'star star-b', src: `${HERO}/star.svg`, alt: '' }),
        h('img', { c: 'cloud cloud-left', src: `${HERO}/cloud-a.svg`, alt: '' }),
        h('img', { c: 'cloud cloud-right', src: `${HERO}/cloud-b.svg`, alt: '' }),
      ),
      h('div', { c: 'hero-copy' },
        h('h1', { 'c': 'hero-title', 'data-yd-content': 'heroTitle' }, 'YuDream'),
        h('p', { 'c': 'hero-slogan', 'data-yd-content': 'heroSlogan' }, '我们写工具，也开服务器。'),
        h('p', { 'c': 'lead', 'data-yd-content': 'heroText' }, '一支做开源工具的团队，维护管理平台、启动器与服务器面板，也运营自己的 Minecraft 世界。'),
        h('div', { c: 'actions' }, link('进入服务器', '#server', 'btn btn-primary'), link('看看产品', '/site/products')),
      ),
    ),

    h('section', { c: 'section', s: { 'padding-top': '32px' } }, h('div', { c: 'wrap' },
      h('div', { 'c': 'stats', 'data-yd-source': 'content:stats', 'data-yo-reveal': '' },
        h('div', { 'c': 'stat', 'data-yd-item': 'true' }, h('b', { 'c': 'stat-value', 'data-yd-text': 'value', 'data-yo-count': '' }, '3'), h('span', { 'c': 'stat-label', 'data-yd-text': 'label' }, '开源产品')),
      ),
    )),

    h('section', { c: 'section', id: 'team', s: { 'padding-top': '0' } }, h('div', { c: 'wrap' },
      h('h2', { c: 'h2' }, '团队'),
      h('p', { 'c': 'manifesto', 'data-yd-content': 'teamManifesto' }, '我们做开源工具，也运营 Minecraft 世界。管理平台、启动器、服务器面板，从后台到玩家桌面，是我们一起维护的一整套东西。'),
      h('div', { 'c': 'grid-3', 'data-yd-source': 'content:teamItems' },
        h('article', { 'c': 'card', 'data-yd-item': 'true', 'data-yo-reveal': '' }, h('h3', { 'c': 'card-title', 'data-yd-text': 'title' }, '开源优先'), h('p', { 'c': 'card-text', 'data-yd-text': 'text' }, '说明')),
      ),
    )),

    h('section', { c: 'section world', id: 'server' },
      [8, 21, 36, 49, 63, 77, 90].map((left, i) => h('i', { c: 'falling', s: { 'left': `${left}%`, 'top': '0', 'animation-delay': `${i * -1.6}s`, 'background': i % 2 ? 'var(--violet)' : 'var(--accent)' }, ...aria })),
      h('div', { c: 'wrap' },
        head('Minecraft 服务器', '地址和在线状态实时更新。'),
        h('div', { 'c': 'grid-3', 'data-yd-source': 'block:server-list', 'data-yd-limit': '6' },
          h('article', { 'c': 'card server-card', 'data-yd-item': 'true' },
            h('div', { c: 'server-row' }, h('h3', { 'c': 'card-title', 'data-yd-text': 'name' }, '生存服'), h('span', { 'c': 'online', 'data-yd-show': 'online' }, h('i', { c: 'pulse-dot', ...aria }), h('span', { 'data-yd-text': 'playersText' }, '0')), h('span', { 'c': 'offline', 'data-yd-hide': 'online' }, '离线')),
            h('p', { 'c': 'card-text', 'data-yd-text': 'description' }, '服务器介绍'),
            h('span', { 'c': 'addr', 'data-yd-text': 'address' }, 'play.example.com'),
          ),
          h('div', { 'c': 'empty', 'data-yd-empty': 'true' }, '服务器信息整理中，稍后再来看看。'),
        ),
        h('div', { 'c': 'steps', 'data-yd-source': 'content:joinSteps' },
          h('article', { 'c': 'card', 'data-yd-item': 'true', 'data-yo-reveal': '' }, h('h3', { 'c': 'card-title', 'data-yd-text': 'title' }, '下载启动器'), h('p', { 'c': 'card-text', 'data-yd-text': 'text' }, '说明')),
        ),
      )),

    h('section', { c: 'section' }, h('div', { c: 'wrap' },
      head('产品', '三个开源项目：管理平台、Minecraft 启动器、服务器面板。'),
      productCard('YuDream Admin', '面向可扩展业务场景的现代化管理平台，业务功能以插件交付。这个站点就运行在它上面。', ['插件运行时', '网站工作台', 'AI Agent', 'MIT'], '/site/products/yudream-admin', h('img', { c: 'banner', src: `${ASSET}/showcase/admin.webp`, alt: 'YuDream Admin 控制台截图', loading: 'lazy' }), '#5b8cff'),
      productCard('YMCL', '专为 to B 设计的 Minecraft 启动器。界面随域下发，整合包权威更新。', ['域自定义', '域热页面', '镜像加速', 'GPL-3.0'], '/site/products/ymcl', h('img', { c: 'banner', src: `${ASSET}/brand/ymcl-banner.webp`, alt: 'YuDream Launcher 宣传图', loading: 'lazy' }), '#ffb84d'),
      productCard('YPanel', '一体化服务器管理面板：多窗口桌面工作台，容器、网站、数据库、多节点与 AI。', ['双工作台', '内网浏览器', 'AI 管家', 'AGPL-3.0'], '/site/products/ypanel', desktopMock(), '#2fd6c8'),
    )),

    h('section', { c: 'section', s: { 'padding-top': '0' } },
      h('div', { c: 'wrap' }, head('官方插件', '业务功能都是独立插件，启用后自动出现在站点导航里。')),
      h('div', { 'c': 'marquee-mask', ...aria }, marqueeRow(PLUGIN_ROWS[0], false), marqueeRow(PLUGIN_ROWS[1], true)),
    ),

    h('section', { c: 'section', id: 'market', s: { 'padding-top': '0' } }, h('div', { c: 'wrap' },
      head('插件市场', '本站发布的插件，可以直接下载。'),
      h('div', { 'c': 'grid-3', 'data-yd-source': 'market:plugins', 'data-yd-limit': '6' },
        h('a', { 'c': 'card card-link', 'href': '/market', 'data-yd-item': 'true', 'data-yd-href': 'url' }, h('h3', { 'c': 'card-title', 'data-yd-text': 'name' }, '插件名称'), h('p', { 'c': 'card-text', 'data-yd-text': 'description' }, '插件说明')),
        h('div', { 'c': 'empty', 'data-yd-empty': 'true' }, '市场里还没有发布的插件。'),
      ),
      h('div', { c: 'section-foot' }, hostLink('打开插件市场', '/market')),
    )),

    h('section', { c: 'section', id: 'events', s: { 'padding-top': '0' } }, h('div', { c: 'wrap' },
      head('大事记'),
      h('div', { 'c': 'grid-3', 'data-yd-source': 'block:timeline', 'data-yd-limit': '3' },
        h('a', { 'c': 'card card-link', 'href': '/timeline', 'data-yd-item': 'true', 'data-yd-href': 'url' }, h('span', { 'c': 'event-time', 'data-yd-text': 'time' }, '2026'), h('h3', { 'c': 'card-title', 'data-yd-text': 'title' }, '事件'), h('p', { 'c': 'card-text', 'data-yd-text': 'summary' }, '说明')),
        h('div', { 'c': 'empty', 'data-yd-empty': 'true' }, '还没有公开的大事记。'),
      ),
      h('div', { c: 'section-foot' }, hostLink('查看全部', '/timeline')),
    )),

    h('section', { c: 'section', s: { 'padding-top': '0' } }, h('div', { c: 'wrap' },
      head('在用的站点', '两所高校的 Minecraft 社团官网，生产部署，没有二次开发。'),
      h('div', { 'c': 'grid-2', 'data-yd-source': 'content:showcases' },
        h('a', { 'c': 'card case', 'href': 'https://www.swustmc.cn/site', 'target': '_blank', 'rel': 'noopener', 'data-yd-item': 'true', 'data-yd-href': 'url', 'data-yo-reveal': '' }, h('img', { 'c': 'case-img', 'src': `${ASSET}/showcase/swustmc.webp`, 'alt': '', 'loading': 'lazy', 'data-yd-src': 'image' }), h('div', { c: 'case-body' }, h('h3', { 'c': 'card-title', 'data-yd-text': 'title' }, '案例'), h('p', { 'c': 'card-text', 'data-yd-text': 'text' }, '说明'))),
      ),
    )),
  )]
}

function productCard(name, text, tags, href, visual, accent) {
  return h('article', { 'c': 'stack-card', 's': { '--pa': accent }, 'data-yo-reveal': '' },
    h('div', {}, h('h3', { c: 'stack-name' }, name), h('p', { c: 'card-text' }, text), h('ul', { c: 'feature-list' }, tags.map(tag => h('li', { c: 'chip' }, tag))), h('div', { c: 'actions' }, link('了解更多', href, 'btn btn-primary'))),
    h('div', { c: 'frame' }, visual),
  )
}

// ---------- 产品总览 ----------
function productsPage() {
  beginScope('products')
  const row = (name, text, license, href) => h('a', { 'c': 'product-row', href, 'data-yo-reveal': '' }, h('div', {}, h('h2', { c: 'stack-name', s: { margin: '0 0 6px' } }, name), h('p', { c: 'card-text' }, text)), h('span', { c: 'chip' }, license))
  return [h('div', { c: 'site' },
    h('section', { c: 'page-hero' }, h('div', { c: 'wrap' }, h('h1', { c: 'page-title' }, '产品'), h('p', { c: 'lead' }, '全部开源。'))),
    h('section', { c: 'section', s: { 'padding-top': '0' } }, h('div', { c: 'wrap' },
      row('YuDream Admin', '面向可扩展业务场景的现代化管理平台', 'MIT', '/site/products/yudream-admin'),
      row('YMCL', '专为 to B 设计的 Minecraft 启动器', 'GPL-3.0', '/site/products/ymcl'),
      row('YPanel', '容器、网站、数据库、多节点、AI，一个面板全搞定', 'AGPL-3.0', '/site/products/ypanel'),
    )),
  )]
}

// ---------- YuDream Admin ----------
function adminPage() {
  beginScope('p-admin')
  const caps = [['系统管理', '用户、角色、部门、菜单、权限、在线用户与安全配置'], ['内容与站点', 'CMS、可视化页面编辑、发布流程、公开站点与 SEO，主题按 themeCode 隔离'], ['知识与智能', '知识库检索、文档解析、AI Provider 管理、Agent 应用与可视化工作流'], ['消息与通信', 'QQ 消息平台、SSE、WebSocket 与入站邮箱核验'], ['集成与自动化', 'HTTP、Python 运行时、消息队列、S3 兼容对象存储与文件预览'], ['数据能力', '数据可视化、图谱检索、Neo4j 与可选的 RAG 扩展']]
  const layers = [['interfaces', 'API 与鉴权：HTTP、SSE、WebSocket 入口'], ['application', '用例编排：把业务流程组织起来'], ['domain', '业务规则：领域模型与不变量'], ['infrastructure', '技术适配：Mongo、Redis、AI、S3 等'], ['plugin runtime', 'JAR 生命周期、菜单权限、Remote 模块、SITE/ADMIN 主题']]
  return [h('div', { c: 'site', s: { '--pa': '#5b8cff', '--pa-deep': '#2f3fdc' } },
    h('section', { c: 'page-hero' }, h('div', { c: 'wrap page-hero-grid' },
      h('div', { 'data-yo-reveal': '' }, h('h1', { c: 'page-title' }, 'YuDream Admin'), h('p', { c: 'lead' }, '面向可扩展业务场景的现代化管理平台。基于 Java 21、Spring Boot 3 与 DDD 分层，通过插件运行时把业务功能与平台核心解耦。'), h('div', { c: 'actions' }, link('在线演示', 'https://ydashow.yudream.online/', 'btn btn-primary', true), link('查看文档', 'https://ydadocs.yudream.online/', 'btn', true))),
      h('div', { 'c': 'frame', 'data-yo-reveal': '' }, h('img', { c: 'banner', src: `${ASSET}/showcase/admin.webp`, alt: 'YuDream Admin 控制台截图' })),
    )),
    h('section', { c: 'section', s: { 'padding-top': '0' } }, h('div', { c: 'wrap' }, h('div', { c: 'stats', 'data-yo-reveal': '' }, [['18', '项平台能力'], ['40', '个官方插件'], ['2', '所高校社团落地'], ['21', 'Java 版本']].map(([value, label]) => h('div', { c: 'stat' }, h('b', { 'c': 'stat-value', 'data-yo-count': '' }, value), h('span', { c: 'stat-label' }, label)))))),
    h('section', { c: 'section' }, h('div', { c: 'wrap' }, head('功能'), h('div', { c: 'grid-3' }, caps.map(([a, b]) => card(a, b))))),
    h('section', { c: 'section' }, h('div', { c: 'wrap' }, head('架构', '平台核心只维护稳定运行时与契约，业务插件独立开发、构建和发布。'), layers.map(([a, b]) => h('div', { 'c': 'layer', 'data-yo-reveal': '' }, h('span', { c: 'layer-name' }, a), h('span', { c: 'card-text' }, b))))),
  )]
}

// ---------- YMCL ----------
function ymclPage() {
  beginScope('p-ymcl')
  const advantages = [['域自定义', '主题与首页卡片布局随域下发，管理员在启动器内完成界面设计，一键发布到整个域，无需重新分发客户端。'], ['域热页面', '域插件以模块化页面向启动器注入功能，服务端发布即热加载生效，上新不受客户端发版节奏限制。'], ['整合包权威更新', '整合包绑定服务器后即可发布，玩家端在启动前自动完成更新，全服版本始终一致。'], ['域账户统一认证', '对接 yggdrasil / authlib-injector 外置登录，会话自动续期，一次登录长期畅玩。'], ['资源镜像加速', 'GitHub 侧资源发布时自动入域内容镜像，安装时镜像优先下载。'], ['完整通用体验', '集成 Modrinth 与 CurseForge 内容生态，一键安装与更新模组、整合包、资源包和光影。']]
  const platforms = [['Windows', '10 / 11 x64，提供 .exe 安装程序'], ['macOS', '通用 .dmg 镜像'], ['Linux', 'x64，提供 .AppImage、.deb、.rpm']]
  return [h('div', { c: 'site', s: { '--pa': '#ffb84d', '--pa-deep': '#a85a12' } },
    h('section', { c: 'page-hero' }, h('div', { c: 'wrap page-hero-grid' },
      h('div', { 'data-yo-reveal': '' }, h('h1', { c: 'page-title' }, 'YMCL'), h('p', { c: 'lead' }, '一款专为 to B 设计的 Minecraft 启动器，由 YuDream Admin Skin 驱动。免费、开源、跨平台。'), h('div', { c: 'actions' }, link('下载最新版', 'https://github.com/mcyudream/YMCL-Axolotl/releases/latest', 'btn btn-primary', true), link('源代码', 'https://github.com/mcyudream/YMCL-Axolotl', 'btn', true))),
      h('div', { 'data-yo-reveal': '' }, h('img', { c: 'banner', src: `${ASSET}/brand/ymcl-banner.webp`, alt: 'YuDream Launcher 宣传图' })),
    )),
    h('section', { c: 'section', s: { 'padding-top': '0' } }, h('div', { c: 'wrap' }, head('功能'), h('div', { c: 'grid-3' }, advantages.map(([a, b]) => card(a, b))))),
    h('section', { c: 'section' }, h('div', { c: 'wrap' }, head('下载', '已安装的用户通过内置签名校验在后台自动更新。'), platforms.map(([a, b]) => h('div', { 'c': 'layer', 'data-yo-reveal': '' }, h('span', { c: 'layer-name' }, a), h('span', { c: 'card-text' }, b))))),
  )]
}

// ---------- YPanel ----------
function ypanelPage() {
  beginScope('p-ypanel')
  const feats = [['双工作台', '多窗口桌面与经典面板共享账号和状态，一键互切'], ['内网浏览器', '面板内直接打开路由器、NAS 等内网管理页'], ['AI 管家', '内置 118+ 工具，写操作默认人工审批，全程审计'], ['容器与应用', 'Compose 编排，应用商店兼容 1Panel 应用格式'], ['网站', '静态站、反向代理、负载均衡，ACME 证书自动续期'], ['数据库', 'MySQL、PostgreSQL、Redis、MongoDB 一站式管理'], ['多节点', 'core + agent 架构，配对码接入，日志中心聚合'], ['安全', 'RBAC 三层权限、2FA、IP 白名单、防火墙与磁盘保护'], ['单二进制交付', '内嵌前端，SQLite 零依赖，GitHub / Gitee 双通道自更新']]
  return [h('div', { c: 'site', s: { '--pa': '#2fd6c8', '--pa-deep': '#0e6b6b' } },
    h('section', { c: 'page-hero' }, h('div', { c: 'wrap page-hero-grid' },
      h('div', { 'data-yo-reveal': '' }, h('h1', { c: 'page-title' }, 'YPanel'), h('p', { c: 'lead' }, '一体化服务器管理面板：容器、网站、数据库、多节点、AI，一个面板全搞定。经典面板与桌面工作台双模式，单机开箱即用，多节点统一纳管。'), h('div', { c: 'actions' }, link('获取 YPanel', 'https://github.com/mcyudream/YPanel/releases', 'btn btn-primary', true), link('源代码', 'https://github.com/mcyudream/YPanel', 'btn', true))),
      h('div', { 'data-yo-reveal': '' }, desktopMock(true)),
    )),
    h('section', { c: 'section', s: { 'padding-top': '0' } }, h('div', { c: 'wrap' }, head('功能'), h('div', { c: 'grid-3' }, feats.map(([a, b]) => card(a, b))))),
    h('section', { c: 'section' }, h('div', { c: 'wrap' }, head('安装', 'Linux（x86_64 / aarch64）systemd 发行版，root 权限；Docker 可选。'), copyLine('curl -sSL https://gitee.com/mcyudream/ypanel/raw/main/deploy/quick_start.sh | bash -s -- --mode panel'))),
  )]
}

// ---------- 外壳：其余公开页由插件注册，主题只提供背景与页头页脚 ----------
function shellPage() {
  beginScope('shell')
  return [h('div', { c: 'site' }, h('main', { c: 'outlet' }, h('div', { 'c': 'wrap', 'data-yd-outlet': 'true' })))]
}

export function pages() {
  const page = (key, name, path, root, settings = {}) => ({ id: `page-${key}`, name, path, root, settings })
  return [
    page('home', '首页', '/', homePage()),
    page('products', '产品', '/products', productsPage()),
    page('admin', 'YuDream Admin', '/products/yudream-admin', adminPage()),
    page('ymcl', 'YMCL', '/products/ymcl', ymclPage()),
    page('ypanel', 'YPanel', '/products/ypanel', ypanelPage()),
    page('shell', '插件页外壳', '/shell', shellPage(), { shell: true, hostRoutes: ['/login', '/register', '/servers', '/activities', '/timeline', '/market', '/wiki'] }),
  ]
}
