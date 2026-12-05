package com.abluepoint.summer.sample.identity;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.qrcode.QRCodeWriter;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.imageio.ImageIO;
import org.apache.commons.codec.binary.Base32;
import org.springframework.web.util.UriUtils;

final class TotpAuthenticator {
    private static final String ISSUER = "Summer";
    private static final Base32 BASE32 = new Base32();
    private static final SecureRandom RANDOM = new SecureRandom();

    private TotpAuthenticator() {}

    static String generateSecret() {
        var seed = new byte[20];
        RANDOM.nextBytes(seed);
        return BASE32.encodeToString(seed);
    }

    static String qrCode(String username, String secret) {
        String account = UriUtils.encode(username.replace(':', '_'), StandardCharsets.UTF_8);
        String uri = "otpauth://totp/" + ISSUER + ":" + account + "?secret=" + secret
                + "&issuer=" + ISSUER + "&algorithm=SHA1&digits=6&period=30";
        try {
            var matrix = new QRCodeWriter().encode(uri, BarcodeFormat.QR_CODE, 240, 240);
            var image = new BufferedImage(matrix.getWidth(), matrix.getHeight(), BufferedImage.TYPE_BYTE_BINARY);
            for (int y = 0; y < matrix.getHeight(); y++)
                for (int x = 0; x < matrix.getWidth(); x++)
                    image.setRGB(x, y, matrix.get(x, y) ? 0xff000000 : 0xffffffff);
            var buffer = new ByteArrayOutputStream();
            ImageIO.write(image, "png", buffer);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(buffer.toByteArray());
        } catch (IOException | WriterException failure) {
            throw new IllegalStateException("Could not produce the authenticator QR code", failure);
        }
    }

    static Long matchingCounter(String secret, Long lastCounter, String code, Instant now) {
        if (code == null || !code.matches("[0-9]{6}")) return null;
        long counter = now.getEpochSecond() / 30;
        byte[] seed = BASE32.decode(secret);
        byte[] submitted = code.getBytes(StandardCharsets.US_ASCII);
        for (long candidate : new long[] {counter, counter - 1, counter + 1}) {
            if ((lastCounter == null || candidate > lastCounter) && MessageDigest.isEqual(
                    codeAt(seed, candidate).getBytes(StandardCharsets.US_ASCII), submitted))
                return candidate;
        }
        return null;
    }

    static String codeAt(byte[] seed, long counter) {
        try {
            var mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(seed, "HmacSHA1"));
            byte[] digest = mac.doFinal(ByteBuffer.allocate(Long.BYTES).putLong(counter).array());
            int offset = digest[digest.length - 1] & 0x0f;
            int binary = ByteBuffer.wrap(digest, offset, Integer.BYTES).getInt() & Integer.MAX_VALUE;
            return String.format(Locale.ROOT, "%06d", binary % 1_000_000);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("HMAC is unavailable", failure);
        }
    }
}
