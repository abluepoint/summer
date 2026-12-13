package com.abluepoint.summer.sample.identity;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import com.abluepoint.summer.sample.mail.MailTemplates;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

@Service
class SecurityEmailVerification {
    enum Purpose {
        SECURITY_EMAIL, TWO_STEP_SETTINGS, TWO_STEP_LOGIN
    }
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration COOLDOWN = Duration.ofMinutes(1);
    private static final Duration VALIDITY = Duration.ofMinutes(10);

    // Publish only after SMTP accepts the message and only while this send still owns the cooldown.
    private static final DefaultRedisScript<Long> ISSUE = new DefaultRedisScript<>("""
            if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 0 end
            redis.call('HSET', KEYS[2], 'proof', ARGV[2], 'attempts', 5)
            redis.call('EXPIRE', KEYS[2], ARGV[3])
            return 1
            """, Long.class);

    private static final DefaultRedisScript<Long> CONSUME = new DefaultRedisScript<>("""
            local proof = redis.call('HGET', KEYS[1], 'proof')
            if not proof then return 0 end
            if proof == ARGV[1] then
                redis.call('DEL', KEYS[1])
                return 1
            end
            if redis.call('HINCRBY', KEYS[1], 'attempts', -1) <= 0 then
                redis.call('DEL', KEYS[1])
            end
            return 0
            """, Long.class);

    record Delivery(long expiresInSeconds, long retryAfterSeconds) {}

    private final StringRedisTemplate redis;
    private final MailTemplates mail;
    private final byte[] masterKey;

    SecurityEmailVerification(StringRedisTemplate redis, MailTemplates mail,
            @Value("${SUMMER_SECURITY_MASTER_KEY:${summer.sample.security.master-key:}}") String masterKey) {
        this.redis = redis;
        this.mail = mail;
        this.masterKey = masterKey.isBlank() ? null : masterKey.getBytes(StandardCharsets.UTF_8);
    }

    Delivery send(AuthUser user, String email) {
        return send(user, email, Purpose.SECURITY_EMAIL, "");
    }

    Delivery send(AuthUser user, String email, Purpose purpose, String binding) {
        String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
        String challenge = key(user, purpose);
        String proof = proof(user, email, code, challenge, binding);
        String cooldown = challenge + ":send";
        String request = UUID.randomUUID().toString();
        if (!Boolean.TRUE.equals(redisCall(() -> redis.opsForValue().setIfAbsent(cooldown, request, COOLDOWN))))
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "发送过于频繁，请于 60 秒后重试");

        if (purpose == Purpose.SECURITY_EMAIL) mail.sendSecurityEmailVerification(email, code, VALIDITY.toMinutes());
        else mail.sendTwoStepVerification(email, code, VALIDITY.toMinutes());
        Long issued = redisCall(() -> redis.execute(ISSUE, List.of(cooldown, challenge),
                request, proof, Long.toString(VALIDITY.toSeconds())));
        if (!Long.valueOf(1).equals(issued))
            throw unavailable("本次验证码发送已超时，请重新发送");
        return new Delivery(VALIDITY.toSeconds(), COOLDOWN.toSeconds());
    }

    void consume(AuthUser user, String email, String code) {
        consume(user, email, code, Purpose.SECURITY_EMAIL, "");
    }

    void consume(AuthUser user, String email, String code, Purpose purpose, String binding) {
        if (code == null)
            throw SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, "请输入邮箱验证码");
        String challenge = key(user, purpose);
        String proof = proof(user, email, code, challenge, binding);
        if (!Long.valueOf(1).equals(redisCall(() -> redis.execute(CONSUME, List.of(challenge), proof))))
            throw SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, "验证码不正确或已失效，请重新发送");
    }

    private static String key(AuthUser user, Purpose purpose) {
        String base = "summer:sample:security-email:{" + user.getId() + "}";
        return purpose == Purpose.SECURITY_EMAIL ? base : base + ":" + purpose.name();
    }

    private String proof(AuthUser user, String email, String code, String challenge, String binding) {
        if (masterKey == null) throw unavailable("邮箱验证服务暂不可用");
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(masterKey, "HmacSHA256"));
            String input = challenge + "\0" + user.credentialRevision() + "\0" + email + "\0" + code;
            if (!binding.isEmpty()) input += "\0" + binding;
            return HexFormat.of().formatHex(mac.doFinal(input.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("HMAC is unavailable", failure);
        }
    }

    static <T> T redisCall(Supplier<T> action) {
        try {
            return action.get();
        } catch (DataAccessException unavailable) {
            throw unavailable("邮箱验证服务暂不可用，请稍后重试");
        }
    }

    private static SummerException unavailable(String message) {
        return SummerException.withMessage(SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE, message);
    }
}
