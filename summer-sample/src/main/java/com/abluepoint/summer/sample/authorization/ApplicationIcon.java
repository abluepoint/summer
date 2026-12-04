package com.abluepoint.summer.sample.authorization;

import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;

/** Validate the actual image and store a bounded thumbnail without uploaded metadata. */
public final class ApplicationIcon {
    private static final int SIZE = 240;
    private static final int MAX_BYTES = 2 * 1024 * 1024;

    private ApplicationIcon() {}

    public static byte[] thumbnail(MultipartFile file) {
        if (file == null) return null;
        if (file.isEmpty() || file.getSize() > MAX_BYTES) throw invalid();
        try (var source = file.getInputStream(); var input = new MemoryCacheImageInputStream(source)) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw invalid();
            var reader = readers.next();
            try {
                var format = reader.getFormatName().toLowerCase(Locale.ROOT);
                if (!format.equals("png") && !format.equals("jpeg")) throw invalid();
                reader.setInput(input, true, true);
                int size = reader.getWidth(0);
                if (size < SIZE || size > 4096 || size != reader.getHeight(0)) throw invalid();
                var options = reader.getDefaultReadParam();
                int interval = Math.max(1, size / SIZE);
                options.setSourceSubsampling(interval, interval, 0, 0);
                var thumbnail = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
                var draw = thumbnail.createGraphics();
                try {
                    draw.drawImage(reader.read(0, options), 0, 0, SIZE, SIZE, null);
                } finally {
                    draw.dispose();
                }
                var bytes = new ByteArrayOutputStream();
                ImageIO.write(thumbnail, "png", bytes);
                return bytes.toByteArray();
            } finally {
                reader.dispose();
            }
        } catch (IOException | IndexOutOfBoundsException failure) {
            throw invalid();
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Application icon must be a square JPEG or PNG, 240–4096 pixels per side and at most 2 MB");
    }
}
