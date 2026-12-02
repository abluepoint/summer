package com.abluepoint.summer.sample.identity;

import static com.abluepoint.summer.sample.identity.AuthUserService.requireActive;

import com.abluepoint.summer.common.error.CommonErrorCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportErrorCode;
import com.abluepoint.summer.sample.storage.FileStoragePolicies;
import com.abluepoint.summer.sample.storage.FileStoragePolicies.IdentityImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.exception.SdkException;

@Service
class PersonalIdentityVerification {
    record State(String status, Instant submittedAt, boolean submissionAvailable,
                 String rejectionReason, String legalName, String maskedIdentityNumber) {
        @Override public String toString() { return "State[status=" + status + "]"; }
    }

    record QueueItem(String username, String status) {}

    record Review(String status, long revision, Instant submittedAt, Instant reviewedAt, String reviewer,
                  String rejectionReason, String legalName, LocalDate identityBirthDate, String identityNumber,
                  String identityAddress) {
        @Override public String toString() { return "Review[redacted]"; }
    }

    record Approval(long revision, String legalName, String identityBirthDate, String identityNumber,
                    String identityAddress) {
        @Override public String toString() { return "Approval[redacted]"; }
    }

    record Rejection(long revision, String rejectionReason) {
        @Override public String toString() { return "Rejection[redacted]"; }
    }

    record Document(byte[] bytes, MediaType type) {}

    private record Submission(Review review, FileStoragePolicies.IdentityDocuments documents) {}

    private static final int[] ID_WEIGHTS = {7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2};

    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final long MAX_PIXELS = 24_000_000;

    private final AuthUserRepository users;
    private final FileStoragePolicies storage;
    private final JdbcTemplate db;

    PersonalIdentityVerification(AuthUserRepository users, FileStoragePolicies storage, JdbcTemplate db) {
        this.users = users;
        this.storage = storage;
        this.db = db;
    }

    @Transactional(readOnly = true)
    State state(String username) {
        return state(find(requireActive(users.findByUsername(username)).getId()));
    }

    @Transactional
    State submit(String username, MultipartFile portraitFile, MultipartFile emblemFile) {
        var user = requireActive(users.lockByUsername(username));
        var existing = find(user.getId());
        if (existing != null && !"REJECTED".equals(existing.review().status())) return state(existing);
        var portrait = image(portraitFile, "人像面");
        var emblem = image(emblemFile, "国徽面");
        if (Arrays.equals(portrait.bytes(), emblem.bytes()))
            throw SummerException.withMessage(CommonErrorCode.INVALID_ARGUMENT, "请分别上传人像面和国徽面的照片");

        try {
            var documents = storage.storeIdentityDocuments(portrait, emblem);
            var now = now();
            if (existing == null) {
                db.update("""
                        insert into summer_personal_identity_verification(account_id, repository_id, portrait_key, emblem_key, submitted_at)
                        values (?, ?, ?, ?, ?)
                        """, user.getId(), documents.repositoryId(), documents.portraitKey(), documents.emblemKey(), Timestamp.from(now));
            } else {
                db.update("""
                        update summer_personal_identity_verification
                        set repository_id=?, portrait_key=?, emblem_key=?, submitted_at=?, status='PENDING',
                            revision=revision+1, reviewed_at=null, reviewer=null, review_reason=null
                        where account_id=?
                        """, documents.repositoryId(), documents.portraitKey(), documents.emblemKey(),
                        Timestamp.from(now), user.getId());
                storage.removeIdentityDocumentsAfterCommit(existing.documents());
            }
            return new State("PENDING", now, false, null, null, null);
        } catch (IOException | SdkException unavailable) {
            throw unavailable();
        }
    }

    @Transactional(readOnly = true)
    List<QueueItem> queue() {
        return db.query("""
                select u.username, v.status from summer_personal_identity_verification v
                join summer_auth_user u on u.id=v.account_id order by u.username
                """, (row, index) -> new QueueItem(row.getString(1), row.getString(2)));
    }

    @Transactional(readOnly = true)
    Review review(String username) {
        var submission = find(AuthUserService.requireExisting(users.findByUsername(username)).getId());
        return submission == null ? new Review("NOT_SUBMITTED", 0, null, null, null, null, null, null, null, null)
                : submission.review();
    }

    @Transactional(readOnly = true)
    Document document(String username, long revision, String side) {
        var submission = find(AuthUserService.requireExisting(users.findByUsername(username)).getId());
        if (submission == null) throw SummerException.withMessage(CommonErrorCode.NOT_FOUND, "尚未提交实名材料");
        requireRevision(submission, revision);
        return document(submission.documents(), side);
    }

    @Transactional
    Review approve(String username, String reviewer, Approval approval) {
        var account = lockForReview(username, reviewer);
        var submission = pending(account, approval.revision());
        String number = approval.identityNumber().toUpperCase(Locale.ROOT);
        LocalDate birthDate;
        try {
            birthDate = LocalDate.parse(approval.identityBirthDate());
        } catch (DateTimeParseException invalidDate) {
            throw invalid("身份证出生日期无效");
        }
        if (birthDate.getYear() < 1 || birthDate.isAfter(LocalDate.now(ZoneId.of("Asia/Shanghai")))
                || !birthDate.format(DateTimeFormatter.BASIC_ISO_DATE).equals(number.substring(6, 14)))
            throw invalid("出生日期须为有效日期，且与身份证号码记载一致");
        int sum = 0;
        for (int index = 0; index < ID_WEIGHTS.length; index++)
            sum += (number.charAt(index) - '0') * ID_WEIGHTS[index];
        if ("10X98765432".charAt(sum % 11) != number.charAt(17))
            throw invalid("身份证号码校验位有误，请对照证件核对");

        document(submission.documents(), "portrait");
        document(submission.documents(), "emblem");
        decide(account, approval.revision(), "APPROVED", reviewer, null, approval.legalName().strip(),
                birthDate, number, approval.identityAddress().strip());
        return find(account).review();
    }

    @Transactional
    Review reject(String username, String reviewer, Rejection rejection) {
        var account = lockForReview(username, reviewer);
        pending(account, rejection.revision());
        decide(account, rejection.revision(), "REJECTED", reviewer, rejection.rejectionReason().strip(),
                null, null, null, null);
        return find(account).review();
    }

    private long lockForReview(String username, String reviewer) {
        var user = AuthUserService.requireExisting(users.lockByUsername(username));
        if (user.username().equals(reviewer)) throw new AccessDeniedException("不能审核本人的实名认证");
        return user.getId();
    }

    private Submission pending(long account, long revision) {
        var submission = find(account);
        if (submission == null) throw SummerException.withMessage(CommonErrorCode.NOT_FOUND, "尚未提交实名材料");
        requireRevision(submission, revision);
        if (!"PENDING".equals(submission.review().status())) throw conflict();
        return submission;
    }

    private static void requireRevision(Submission submission, long revision) {
        if (submission.review().revision() != revision) throw conflict();
    }

    private void decide(long account, long revision, String decision, String reviewer, String reason,
                        String legalName, LocalDate birthDate, String number, String address) {
        var reviewedAt = Timestamp.from(now());
        int changed = db.update("""
                update summer_personal_identity_verification
                set status=?, reviewed_at=?, reviewer=?, review_reason=?, legal_name=?, identity_birth_date=?,
                    identity_number=?, identity_address=?
                where account_id=? and revision=? and status='PENDING'
                """, decision, reviewedAt, reviewer, reason, legalName, birthDate, number, address, account, revision);
        if (changed != 1) throw conflict();
        db.update("""
                insert into summer_personal_identity_review_event(account_id, submission_revision, decision, reviewer, reviewed_at)
                values (?, ?, ?, ?, ?)
                """, account, revision, decision, reviewer, reviewedAt);
    }

    private Submission find(long accountId) {
        return db.query("select * from summer_personal_identity_verification where account_id=?",
                (row, index) -> new Submission(
                        new Review(row.getString("status"), row.getLong("revision"), timestamp(row, "submitted_at"),
                                timestamp(row, "reviewed_at"), row.getString("reviewer"), row.getString("review_reason"),
                                row.getString("legal_name"), row.getObject("identity_birth_date", LocalDate.class),
                                row.getString("identity_number"), row.getString("identity_address")),
                        new FileStoragePolicies.IdentityDocuments(row.getString("repository_id"),
                                row.getString("portrait_key"), row.getString("emblem_key"))), accountId)
                .stream().findFirst().orElse(null);
    }

    private State state(Submission submission) {
        if (submission == null)
            return new State("NOT_SUBMITTED", null, storage.identityDocument().repositoryId() != null, null, null, null);
        var review = submission.review();
        String number = review.identityNumber();
        String masked = number == null ? null : "**************" + number.substring(14);
        return new State(review.status(), review.submittedAt(), "REJECTED".equals(review.status())
                && storage.identityDocument().repositoryId() != null, review.rejectionReason(), review.legalName(), masked);
    }

    private Document document(FileStoragePolicies.IdentityDocuments documents, String side) {
        String key = "portrait".equals(side) ? documents.portraitKey() : documents.emblemKey();
        try (var input = storage.readIdentityDocument(documents.repositoryId(), key)) {
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length == 0 || bytes.length > MAX_BYTES) throw unavailable();
            return new Document(bytes, key.endsWith(".png") ? MediaType.IMAGE_PNG : MediaType.IMAGE_JPEG);
        } catch (IOException | SdkException failure) {
            throw unavailable();
        }
    }

    private static Instant timestamp(ResultSet row, String column) throws SQLException {
        var value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private static SummerException invalid(String message) {
        return SummerException.withMessage(CommonErrorCode.INVALID_ARGUMENT, message);
    }

    private static SummerException conflict() {
        return SummerException.withMessage(CommonErrorCode.CONFLICT, "实名材料或审核状态已变化，请刷新后再处理");
    }

    private static SummerException unavailable() {
        return SummerException.withMessage(SampleTransportErrorCode.DEPENDENCY_UNAVAILABLE, "实名身份证存储暂不可用，请稍后重试");
    }

    private static IdentityImage image(MultipartFile file, String side) {
        if (file.isEmpty() || file.getSize() > MAX_BYTES)
            throw SummerException.withMessage(CommonErrorCode.INVALID_ARGUMENT, side + "请选择不超过 8 MB 的照片");
        try {
            byte[] bytes = file.getBytes();
            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) throw invalidImage(side);
                var reader = readers.next();
                try {
                    String extension = switch (reader.getFormatName().toLowerCase(Locale.ROOT)) {
                        case "png" -> ".png";
                        case "jpeg" -> ".jpg";
                        default -> throw invalidImage(side);
                    };
                    reader.setInput(input, true, true);
                    if ((long) reader.getWidth(0) * reader.getHeight(0) > MAX_PIXELS) throw invalidImage(side);
                    reader.read(0);
                    return new IdentityImage(bytes, extension);
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException | IllegalArgumentException invalid) {
            throw invalidImage(side);
        }
    }

    private static SummerException invalidImage(String side) {
        return SummerException.withMessage(CommonErrorCode.INVALID_ARGUMENT, side + "请选择有效的 JPG 或 PNG 图片，像素总数不超过 2400 万");
    }
}
