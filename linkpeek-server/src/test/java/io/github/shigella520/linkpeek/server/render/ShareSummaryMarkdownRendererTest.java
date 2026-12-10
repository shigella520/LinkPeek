package io.github.shigella520.linkpeek.server.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShareSummaryMarkdownRendererTest {
    @Test
    void rendersHeadingsListsLinksAndEscapesRawHtml() {
        String markdown = """
                # 分享总结报告正文

                ## 关键洞察

                - 链接分享增长
                - **内容洞察**稳定
                - [图片测试标题](https://example.com/image)
                - 裸链接 https://example.com/plain
                - <script>alert(1)</script>
                """;

        String html = ShareSummaryMarkdownRenderer.toHtml(markdown);

        assertTrue(html.contains("<h2>分享总结报告正文</h2>"));
        assertTrue(html.contains("<strong>内容洞察</strong>稳定"));
        assertTrue(html.contains("<a href=\"https://example.com/image\" target=\"_blank\" rel=\"noreferrer\">图片测试标题</a>"));
        assertTrue(html.contains("<a href=\"https://example.com/plain\" target=\"_blank\" rel=\"noreferrer\">https://example.com/plain</a>"));
        assertTrue(html.contains("&lt;script&gt;"));
        assertFalse(html.contains("<script>"));
    }

    @Test
    void rendersMarkdownThematicBreakAsHtmlRule() {
        assertEquals("<p>上半部分</p>\n<hr>\n<p>下半部分</p>", ShareSummaryMarkdownRenderer.toHtml("上半部分\n\n---\n\n下半部分"));
    }
}
