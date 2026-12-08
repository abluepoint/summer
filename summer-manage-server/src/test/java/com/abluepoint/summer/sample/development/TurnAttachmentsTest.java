package com.abluepoint.summer.sample.development;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

class TurnAttachmentsTest {
    @Test
    void detectsImagesByContentAndComparesRetriesAcrossStagedCopies() throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(5, 4, BufferedImage.TYPE_INT_RGB), "png", bytes);
        var picture = new MockMultipartFile("files", "截图.png", null, bytes.toByteArray());
        var text = new MockMultipartFile("files", "笔记.txt", "image/png", new byte[] {65});
        var changed = new MockMultipartFile("files", "笔记.txt", "image/png", new byte[] {66});
        var first = TurnAttachments.receive(List.of(picture, text));
        var retry = TurnAttachments.receive(List.of(picture, text));
        var different = TurnAttachments.receive(List.of(picture, changed));
        try {
            assertThat(first.previews.getFirst().thumbnail()).startsWith("data:image/png;base64,");
            assertThat(first.previews.getLast().thumbnail()).isNull();
            assertThat(first.files.getLast().image()).isFalse();
            assertThat(Files.readAllBytes(first.files.getLast().path())).containsExactly(65);
            assertThat(first.sameContent(retry)).isTrue();
            assertThat(first.sameContent(different)).isFalse();
        } finally {
            first.remove();
            retry.remove();
            different.remove();
        }
        assertThat(first.files.getFirst().path().getParent()).doesNotExist();
    }

    @Test
    void rejectsPathsAndTooManyFiles() {
        var invalid = new MockMultipartFile("files", "../test.txt", null, new byte[0]);
        assertThatThrownBy(() -> TurnAttachments.receive(List.of(invalid))).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> TurnAttachments.receive(java.util.Collections.nCopies(9, invalid)))
                .isInstanceOf(ResponseStatusException.class);
    }
}
