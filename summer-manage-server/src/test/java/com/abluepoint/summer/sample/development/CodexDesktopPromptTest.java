package com.abluepoint.summer.sample.development;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class CodexDesktopPromptTest {
    private static final String HEADER = "# Files mentioned by the user:\n\n";
    private static final String FILE = "## 介绍.pptx: /Users/demo/介绍.pptx\n";
    private static final String REQUEST = "\n## My request:\n";

    @Test
    void preservesTheRequestIncludingItsOwnHeadingsAndPaths() {
        var body = "说明\n\n## My request:\nSource Files ID: 原文\n    /home/demo/文件";
        var input = HEADER + FILE + "## 表 1.xlsx: C:\\Users\\demo\\表 1.xlsx\n" + REQUEST + body;
        var prompt = CodexDesktopPrompt.parse(input.replace("\n", "\r\n"));
        assertThat(prompt.text()).isEqualTo(body);
        assertThat(prompt.attachments()).extracting(TurnAttachments.Preview::name)
                .containsExactly("介绍.pptx", "表 1.xlsx");
    }

    @Test
    void attachmentOnlyMessagesUseTheFirstFileAsTheTitle() {
        var input = HEADER + FILE + REQUEST;
        assertThat(CodexDesktopPrompt.parse(input).text()).isEmpty();
        assertThat(CodexDesktopPrompt.previewTitle(input)).isEqualTo("介绍.pptx");
    }

    @Test
    void leavesOrdinaryTextIncompleteHeadersAndQuotedExamplesAlone() {
        for (var input : List.of("普通请求" + REQUEST + "附注", "举例" + HEADER + FILE + REQUEST + "正文",
                HEADER + FILE, HEADER + REQUEST + "正文", HEADER + FILE + "我的补充\n" + REQUEST + "正文",
                HEADER + "## /private/file: /private/file\n" + REQUEST + "正文")) {
            var prompt = CodexDesktopPrompt.parse(input);
            assertThat(prompt.text()).isEqualTo(input);
            assertThat(prompt.attachments()).isEmpty();
        }
    }
}
