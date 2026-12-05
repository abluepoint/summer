package com.abluepoint.summer.sample.mail;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ErrorCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.storage.FileStoragePolicies;
import com.abluepoint.summer.sample.storage.FileStoragePolicies.MailTemplateImageLocation;
import com.abluepoint.summer.sample.storage.FileStoragePolicies.MailTemplateImagePolicy;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLConnection;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class MailTemplateImages {
    private static final String REFERENCE = "cid:";
    private static final Map<String, String> EXTENSIONS = Map.of("image/png", "png", "image/jpeg", "jpg", "image/gif", "gif");
    record Upload(String mediaType, byte[] bytes, String hash) {}
    private record Stored(String id, MailTemplateImageLocation location, String mediaType, String hash) {}

    private final JdbcTemplate db;
    private final FileStoragePolicies storage;

    MailTemplateImages(JdbcTemplate db, FileStoragePolicies storage) {
        this.db = db;
        this.storage = storage;
    }

    String store(int templateId, Document content) {
        var elements = content.select("img");
        var uploads = elements.stream().map(image -> decode(image.attr("src"))).toList();
        var existing = attachments(templateId);
        var byHash = new HashMap<String, Stored>();
        for (var item : existing) byHash.put(item.hash(), item);
        var retained = new HashSet<String>();
        MailTemplateImagePolicy policy = null;
        for (int index = 0; index < uploads.size(); index++) {
            var image = uploads.get(index);
            var stored = byHash.get(image.hash());
            if (stored == null) {
                if (policy == null) {
                    policy = storage.mailTemplateImages();
                    if (policy.repositoryId() == null) throw ImageError.STORAGE_REQUIRED.exception();
                }
                stored = insert(templateId, policy, image);
                byHash.put(image.hash(), stored);
            }
            retained.add(stored.id());
            elements.get(index).attr("src", REFERENCE + stored.id());
        }
        var removed = new ArrayList<MailTemplateImageLocation>();
        for (var item : existing) {
            if (retained.contains(item.id())) continue;
            db.update("delete from summer_mail_template_image where id=? and template_id=?", item.id(), templateId);
            removed.add(item.location());
        }
        storage.removeMailTemplateImagesAfterCommit(removed);
        return content.body().html();
    }

    String expand(int templateId, String html) {
        if (!html.contains(REFERENCE)) return html;
        var doc = Jsoup.parseBodyFragment(html);
        doc.outputSettings().prettyPrint(false);
        var images = doc.select("img[src^=\"" + REFERENCE + "\"]");
        if (images.isEmpty()) return html;
        var byId = new HashMap<String, Stored>();
        var encoded = new HashMap<String, String>();
        for (var item : attachments(templateId)) byId.put(item.id(), item);
        for (var image : images) {
            var id = image.attr("src").substring(REFERENCE.length());
            var attachment = byId.get(id);
            if (attachment == null) throw ImageError.IMAGE_UNAVAILABLE.exception();
            image.attr("src", encoded.computeIfAbsent(id, key -> dataUrl(attachment)));
        }
        return doc.body().html();
    }

    List<MailTemplateImageLocation> locations(int templateId) {
        return attachments(templateId).stream().map(Stored::location).toList();
    }

    void removeAfterCommit(List<MailTemplateImageLocation> locations) {
        storage.removeMailTemplateImagesAfterCommit(locations);
    }

    private List<Stored> attachments(int templateId) {
        return db.query("""
                select id,repository_id,object_key,media_type,sha256 from summer_mail_template_image where template_id=?
                """, (row, index) -> new Stored(row.getString("id"),
                new MailTemplateImageLocation(row.getString("repository_id"), row.getString("object_key")),
                row.getString("media_type"), row.getString("sha256")), templateId);
    }

    private Stored insert(int templateId, MailTemplateImagePolicy policy, Upload image) {
        var id = UUID.randomUUID();
        var location = storage.storeMailTemplateImage(policy, id, EXTENSIONS.get(image.mediaType()), image.bytes());
        db.update("""
                insert into summer_mail_template_image (id,template_id,repository_id,object_key,media_type,sha256)
                values (?,?,?,?,?,?)
                """, id.toString(), templateId, location.repositoryId(), location.key(), image.mediaType(), image.hash());
        return new Stored(id.toString(), location, image.mediaType(), image.hash());
    }

    private String dataUrl(Stored attachment) {
        byte[] bytes = storage.readMailTemplateImage(attachment.location());
        if (bytes.length > FileStoragePolicies.MAX_MAIL_TEMPLATE_IMAGE_BYTES || !hash(bytes).equals(attachment.hash()))
            throw ImageError.IMAGE_UNAVAILABLE.exception();
        return "data:" + attachment.mediaType() + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }

    static Upload decode(String src) {
        int delimiter = src.indexOf(',');
        if (delimiter < 0 || !src.startsWith("data:") || !src.substring(0, delimiter).endsWith(";base64"))
            throw ImageError.INVALID_IMAGE.exception();
        String mediaType = src.substring(5, delimiter - 7);
        int limit = FileStoragePolicies.MAX_MAIL_TEMPLATE_IMAGE_BYTES;
        if (!EXTENSIONS.containsKey(mediaType) || src.length() - delimiter - 1 > (limit + 2) / 3 * 4)
            throw ImageError.INVALID_IMAGE.exception();
        try {
            byte[] bytes = Base64.getDecoder().decode(src.substring(delimiter + 1));
            if (bytes.length <= limit && mediaType.equals(URLConnection.guessContentTypeFromStream(new ByteArrayInputStream(bytes))))
                return new Upload(mediaType, bytes, hash(bytes));
        } catch (IllegalArgumentException | IOException malformed) {
            throw ImageError.INVALID_IMAGE.exception();
        }
        throw ImageError.INVALID_IMAGE.exception();
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private enum ImageError implements ErrorCode {
        INVALID_IMAGE(ErrorCategory.INVALID_ARGUMENT, "Upload PNG, JPEG, or GIF images up to 512 KB each."),
        STORAGE_REQUIRED(ErrorCategory.CONFLICT, "Configure the mail template image storage policy before saving images."),
        IMAGE_UNAVAILABLE(ErrorCategory.INTERNAL_ERROR, "A saved mail template image is unavailable.");

        private final ErrorCategory category;
        private final String message;

        ImageError(ErrorCategory category, String message) {
            this.category = category;
            this.message = message;
        }

        public String code() { return "MAIL_TEMPLATE_" + name(); }
        public String defaultMessage() { return message; }
        public ErrorCategory category() { return category; }
        SummerException exception() { return SummerException.withMessage(this, message); }
    }
}
