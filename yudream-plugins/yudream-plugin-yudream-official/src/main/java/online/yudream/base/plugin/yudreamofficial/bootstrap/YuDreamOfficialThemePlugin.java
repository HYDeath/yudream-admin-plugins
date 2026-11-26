package online.yudream.base.plugin.yudreamofficial.bootstrap;

import online.yudream.base.plugin.spi.annotation.PluginFrontend;
import online.yudream.base.plugin.spi.annotation.PluginSpec;
import online.yudream.base.plugin.spi.annotation.PluginTheme;
import online.yudream.base.plugin.spi.core.YuDreamPlugin;
import online.yudream.base.plugin.spi.theme.PluginThemeScope;

/**
 * YuDream 官网主题插件：不注册任何业务端点与前端页面。主题是一份网站工作台站点，
 * 经 {@link PluginTheme#homePreset()} 指向的 {@code site-preset.json}（studioPackage）随 JAR 分发，
 * 媒体放在同一资产目录、按插件资产路由引用；SITE 主题激活时宿主在该主题尚无站点时导入并发布，
 * 之后产品页与内容由管理员在网站工作台与「站点内容」页维护，升级插件不覆盖已有站点。
 * 其余栏目来自其他插件的公开路由，由导航 appendAuto 追加；滚动动效与交互由前端远程模块增强。
 */
@PluginSpec(code = YuDreamOfficialThemePlugin.CODE, name = "YuDream 官网主题", version = YuDreamOfficialThemePlugin.VERSION,
        description = "YuDream 团队官网：品牌首页、团队与 Minecraft 服务器介绍、多产品页，站点由网站工作台编辑")
@PluginFrontend(moduleName = YuDreamOfficialThemePlugin.CODE)
@PluginTheme(code = YuDreamOfficialThemePlugin.CODE, name = "YuDream 官网",
        description = "新月与悬浮方块岛的品牌世界：团队与服务器首页、多产品页，页面可在网站工作台编辑",
        scopes = {PluginThemeScope.SITE},
        styles = {"theme.css"},
        preview = "preview.png",
        homePreset = "site-preset.json")
public final class YuDreamOfficialThemePlugin implements YuDreamPlugin {

    public static final String CODE = "yudream-official";
    public static final String VERSION = "1.0.0";
}
