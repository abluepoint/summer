package com.abluepoint.summer.sample.development;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class CodexDesktopPromptTest {
    @Test
    void parsesCurrentDesktopMetadataAndBindsEachImageToTheStructuredPart() {
        var text = HEADER + FILE + "Source Files ID: example\n"
                + "## 图片.png: /tmp/图片.png\nImage attachment: true\n"
                + "For Spaces imports, pass the attachment's Source Files ID as source_file_id. Use create_spreadsheet for XLSX and create_spaces_artifact for PPTX.\n"
                + REQUEST + "请查看";
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        var message = json.createObjectNode().put("id", "item").put("clientId", "desktop");
        var parts = message.putArray("content");
        parts.addObject().put("type", "text").put("text", text);
        parts.addObject().put("type", "localImage");
        parts.addObject().put("type", "localImage");
        var prompt = new java.util.StringJoiner("\n");
        var files = new java.util.ArrayList<TurnAttachments.Preview>();
        CodexDesktopPrompt.append(message, prompt, files);
        assertThat(prompt.toString()).isEqualTo("请查看");
        assertThat(files).extracting(TurnAttachments.Preview::name).containsExactly("介绍.pptx", "图片.png", "图片 3");
        assertThat(files).extracting(TurnAttachments.Preview::fileId).containsExactlyElementsOf(
                List.of("item:file:0", "item:image:1", "item:image:2").stream()
                        .map(key -> "input-" + org.apache.commons.codec.digest.DigestUtils.sha256Hex(key)).toList());
        assertThat(json.writeValueAsString(files)).doesNotContain("example", "/Users/", "/tmp/");
        message.remove("clientId");
        files.clear();
        CodexDesktopPrompt.append(message, prompt, files);
        assertThat(files.getFirst().fileId()).isNull();
    }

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
