package com.abluepoint.summer.sample.identity;

import static com.abluepoint.summer.sample.identity.SecurityEmailVerification.Purpose.TWO_STEP_LOGIN;
import static com.abluepoint.summer.sample.identity.SecurityEmailVerification.Purpose.TWO_STEP_SETTINGS;
import static com.abluepoint.summer.sample.identity.SecurityEmailVerification.redisCall;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.sample.error.SampleTransportReturnCode;
import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class TwoStepVerification {
    enum Factor { EMAIL, AUTHENTICATOR }

    record State(boolean emailAvailable, boolean emailEnabled, boolean authenticatorEnabled) {}
    record Setup(String secret, String qrCode) {
        @Override public String toString() { return "Setup[redacted]"; }
    }
    record Pending(String username, long accountId, String revision, String nonce, Instant expiresAt,
                   boolean emailEnabled, boolean rememberMe) implements Serializable {
        @Override public String toString() { return "Pending[redacted]"; }
    }

    private static final Duration VALIDITY = Duration.ofMinutes(10);
    private static final DefaultRedisScript<Long> COUNT_ATTEMPT = new DefaultRedisScript<>("""
            local attempts = redis.call('INCR', KEYS[1])
            if attempts == 1 then redis.call('EXPIRE', KEYS[1], 60) end
            return attempts
            """, Long.class);

    private final AuthUserRepository repository;
    private final AuthUserService users;
    private final SecurityEmailVerification email;
    private final StringRedisTemplate redis;
    private final TextEncryptor encryption;

    TwoStepVerification(AuthUserRepository repository, AuthUserService users, SecurityEmailVerification email,
                        StringRedisTemplate redis,
                        @Value("${SUMMER_SECURITY_MASTER_KEY:${summer.sample.security.master-key:}}") String masterKey) {
        this.repository = repository;
        this.users = users;
        this.email = email;
        this.redis = redis;
        encryption = masterKey.isBlank() ? null : Encryptors.delux(masterKey, "74776f2d737465702d746f74702d7631");
    }

    State state(String username) {
        return state(AuthUserService.requireActive(repository.findByUsername(username)));
    }

    SecurityEmailVerification.Delivery sendSettingsEmail(String username, String password) {
        var user = AuthUserService.requireActive(repository.findByUsername(username));
        users.requireCurrentPassword(user, password);
        requireVerifiedEmail(user);
        return email.send(user, user.securityEmail(), TWO_STEP_SETTINGS, Boolean.toString(!user.twoStepEmailEnabled()));
    }

    @Transactional
    State saveEmail(String username, String password, boolean enabled, String code) {
        var user = AuthUserService.requireActive(repository.lockByUsername(username));
        users.requireCurrentPassword(user, password);
        if (user.twoStepEmailEnabled() == enabled) throw conflict("设置已更新，请刷新后重试");
        requireVerifiedEmail(user);
        checkAttempt(user, "settings");
        email.consume(user, user.securityEmail(), code, TWO_STEP_SETTINGS, Boolean.toString(enabled));
        user.twoStepEmailEnabled(enabled);
        rotateCredentials(user);
        return state(user);
    }

    @Transactional
    Setup startAuthenticatorSetup(String username, String password) {
        var user = AuthUserService.requireActive(repository.lockByUsername(username));
        users.requireCurrentPassword(user, password);
        if (user.twoStepTotpCipher() != null) throw conflict("请先关闭当前绑定的身份验证器");
        String secret = TotpAuthenticator.generateSecret();
        String cipher = encryption().encrypt(secret);
        String setupKey = setupKey(user);
        redisCall(() -> {
            redis.opsForValue().set(setupKey, cipher, VALIDITY);
            return null;
        });
        return new Setup(secret, TotpAuthenticator.qrCode(user.username(), secret));
    }

    @Transactional
    State saveAuthenticator(String username, String password, boolean enabled, String code) {
        var user = AuthUserService.requireActive(repository.lockByUsername(username));
        users.requireCurrentPassword(user, password);
        if ((user.twoStepTotpCipher() != null) == enabled) throw conflict("设置已更新，请刷新后重试");
        checkAttempt(user, "settings");
        String cipher = enabled ? redisCall(() -> redis.opsForValue().get(setupKey(user))) : user.twoStepTotpCipher();
        if (cipher == null) throw conflict("绑定已过期，请重新生成身份验证器密钥");
        long counter = verifyAuthenticator(cipher, user.twoStepTotpLastCounter(), code);
        if (enabled) {
            user.twoStepTotp(cipher, counter);
            redisCall(() -> redis.delete(setupKey(user)));
        } else {
            user.twoStepTotp(null, null);
        }
        rotateCredentials(user);
        return state(user);
    }

    Pending afterPassword(AuthUserService.LocalLoginUser authenticated, boolean rememberMe) {
        var user = repository.findByUsername(authenticated.getUsername()).filter(AuthUser::active)
                .orElseThrow(() -> new BadCredentialsException("Credentials are no longer current"));
        if (!Objects.equals(user.credentialRevision(), authenticated.credentialRevision()))
            throw new BadCredentialsException("Credentials are no longer current");
        if (factors(user).isEmpty()) return null;
        return new Pending(user.username(), user.getId(), user.credentialRevision(), UUID.randomUUID().toString(),
                Instant.now().plus(VALIDITY), user.twoStepEmailEnabled(), rememberMe);
    }

    List<Factor> loginFactors(Pending pending) {
        return factors(pendingUser(pending, false));
    }

    SecurityEmailVerification.Delivery sendLoginEmail(Pending pending) {
        var user = pendingUser(pending, false);
        if (!user.twoStepEmailEnabled()) throw invalid("该账号未开启邮箱两步验证");
        requireVerifiedEmail(user);
        return email.send(user, user.securityEmail(), TWO_STEP_LOGIN, pending.nonce());
    }

    @Transactional
    AuthUserService.LocalLoginUser finishLogin(Pending pending, Factor factor, String code) {
        var user = pendingUser(pending, true);
        if (!factors(user).contains(factor)) throw invalid("请选择已启用的验证方式");
        if (code == null || !code.matches("[0-9]{6}")) throw invalid("请输入 6 位验证码");
        checkAttempt(user, "login");
        if (factor == Factor.EMAIL) {
            requireVerifiedEmail(user);
            email.consume(user, user.securityEmail(), code, TWO_STEP_LOGIN, pending.nonce());
        } else {
            user.twoStepTotpLastCounter(verifyAuthenticator(user.twoStepTotpCipher(), user.twoStepTotpLastCounter(), code));
        }
        String completed = key(user) + ":completed:" + pending.nonce();
        if (!Boolean.TRUE.equals(redisCall(() -> redis.opsForValue().setIfAbsent(completed, "1", VALIDITY))))
            throw invalid("此次验证已完成，请重新登录");
        return new AuthUserService.LocalLoginUser(user);
    }

    private AuthUser pendingUser(Pending pending, boolean lock) {
        if (pending == null || !Instant.now().isBefore(pending.expiresAt())) throw invalid("登录验证已过期，请重新登录");
        var result = lock ? repository.lockByUsername(pending.username()) : repository.findByUsername(pending.username());
        return result.filter(user -> user.active() && user.getId() == pending.accountId()
                        && Objects.equals(user.credentialRevision(), pending.revision()))
                .orElseThrow(() -> invalid("登录状态已变化，请重新登录"));
    }

    private long verifyAuthenticator(String cipher, Long lastCounter, String code) {
        String secret = encryption().decrypt(cipher);
        Long counter = TotpAuthenticator.matchingCounter(secret, lastCounter, code, Instant.now());
        if (counter == null) throw invalid("动态验证码不正确、已过期或已使用，请输入新的验证码");
        return counter;
    }

    private static List<Factor> factors(AuthUser user) {
        if (user.twoStepEmailEnabled())
            return user.twoStepTotpCipher() == null ? List.of(Factor.EMAIL) : List.of(Factor.EMAIL, Factor.AUTHENTICATOR);
        return user.twoStepTotpCipher() == null ? List.of() : List.of(Factor.AUTHENTICATOR);
    }

    private static State state(AuthUser user) {
        return new State(user.securityEmailVerified() && user.securityEmail() != null,
                user.twoStepEmailEnabled(), user.twoStepTotpCipher() != null);
    }

    private static void requireVerifiedEmail(AuthUser user) {
        if (!state(user).emailAvailable()) throw conflict("请先验证安全邮箱");
    }

    private void checkAttempt(AuthUser user, String operation) {
        long attempts = redisCall(() -> redis.execute(COUNT_ATTEMPT, List.of(key(user) + ":attempts:" + operation)));
        if (attempts > 5) throw conflict("验证次数过多，请稍候再试");
    }

    private TextEncryptor encryption() {
        if (encryption == null)
            throw SummerException.withMessage(SampleTransportReturnCode.DEPENDENCY_UNAVAILABLE, "身份验证器服务暂不可用");
        return encryption;
    }

    private static String key(AuthUser user) {
        return "summer:sample:two-step:{" + user.getId() + "}";
    }

    private static String setupKey(AuthUser user) {
        return key(user) + ":setup:" + user.credentialRevision();
    }

    private static void rotateCredentials(AuthUser user) {
        user.credentialRevision(UUID.randomUUID().toString());
    }

    private static SummerException conflict(String message) {
        return SummerException.withMessage(CommonReturnCode.CONFLICT, message);
    }

    private static SummerException invalid(String message) {
        return SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, message);
    }
}
