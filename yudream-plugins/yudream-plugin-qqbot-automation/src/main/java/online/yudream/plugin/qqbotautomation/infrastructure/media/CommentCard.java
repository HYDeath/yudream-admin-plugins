package online.yudream.plugin.qqbotautomation.infrastructure.media;

import java.util.List;

/** 静态、无外部资源的评论图片；平台文字只作为转义后的文本参与渲染。 */
public final class CommentCard {
    private CommentCard() {}
    public static String html(MediaResolver.Post post, List<MediaResolver.Comment> comments) {
        var rows = new StringBuilder();
        int index = 0;
        for (var comment : comments.stream().limit(10).toList()) {
            rows.append("<article><div class=meta><span class=number>").append(++index)
                    .append("</span><strong>").append(escape(shorten(comment.author(), 24)))
                    .append("</strong><span class=likes>赞 ").append(Math.max(0, comment.likes()))
                    .append("</span></div><p>").append(escape(shorten(comment.text(), 180))).append("</p></article>");
        }
        String platform = post.commentSource() != null && "bilibili".equals(post.commentSource().platform()) ? "B 站" : "抖音";
        return """
                <!doctype html><html lang="zh-CN"><head><meta charset="UTF-8"><style>
                *{box-sizing:border-box}body{margin:0;background:#eef1f6;font-family:"Noto Sans CJK SC","Microsoft YaHei",sans-serif;color:#182230}
                #comments-card{width:900px;padding:36px;background:#f4f6fa}header{margin-bottom:24px}small{font-size:17px;color:#66758a}
                h1{font-size:32px;margin:8px 0 12px}h2{font-size:21px;font-weight:500;line-height:1.55;margin:0;overflow-wrap:anywhere}
                article{padding:20px 24px;background:#fff;border-radius:16px;margin:12px 0;break-inside:avoid}
                .meta{display:flex;align-items:center;gap:12px;font-size:20px}.number{font-size:16px;color:#68788e;width:24px}
                strong{max-width:580px;overflow-wrap:anywhere}.likes{margin-left:auto;white-space:nowrap;font-size:16px;color:#728197}
                p{margin:12px 0 0 36px;font-size:22px;line-height:1.55;white-space:pre-wrap;overflow-wrap:anywhere}
                footer{font-size:16px;color:#728197;margin-top:22px}
                </style></head><body><main id="comments-card"><header><small>""" + platform + " · 评论区</small><h1>看看大家怎么说</h1><h2>"
                + escape(shorten(post.title(), 100)) + "</h2></header>" + rows + "<footer>选取 " + index
                + " 条可见文字评论 · 按平台返回顺序 · 长评论已节选</footer></main></body></html>";
    }
    private static String shorten(String value, int limit) {
        if (value == null) return "";
        // 限制换行和码点数，避免超长评论令整图超过渲染高度上限，也不截断 emoji 代理对。
        String text = value.strip().replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}]+", " ");
        return text.codePointCount(0, text.length()) <= limit ? text : text.substring(0, text.offsetByCodePoints(0, limit)) + "…";
    }
    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }
}
