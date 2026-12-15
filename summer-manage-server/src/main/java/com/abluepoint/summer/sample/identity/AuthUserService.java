package com.abluepoint.summer.sample.identity;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.mvc.validate.FieldValues;
import com.abluepoint.summer.sample.dictionary.BusinessDictionaryOptions;
import com.abluepoint.summer.sample.enterprise.CustomerTenantDirectory;
import com.abluepoint.summer.security.autoconfigure.storage.SummerIdentityStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.nio.charset.StandardCharsets;

@Service
class AuthUserService implements SummerIdentityStore {
    private final BusinessDictionaryOptions options;
    private final AuthUserRepository repository;
    private final CustomerTenantDirectory customers;
    private final PasswordEncoder passwordEncoder;
    private final SecurityEmailVerification emailVerification;
    private final String bootstrapUsername;
    private final String bootstrapPassword;

    AuthUserService(BusinessDictionaryOptions options, AuthUserRepository repository, PasswordEncoder passwordEncoder, SecurityEmailVerification emailVerification, CustomerTenantDirectory customers,
                    @Value("${summer.security.authorization-server.user.username:}") String bootstrapUsername,
                    @Value("${summer.security.authorization-server.user.password:}") String bootstrapPassword) {
        this.options = options;
        this.repository = repository;
        this.customers = customers;
        this.passwordEncoder = passwordEncoder;
        this.emailVerification = emailVerification;
        this.bootstrapUsername = bootstrapUsername;
        this.bootstrapPassword = bootstrapPassword;
    }

    @org.springframework.core.annotation.Order(0)
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    void bootstrapFirstAccount() {
        if (bootstrapUsername == null || bootstrapUsername.isBlank() || bootstrapPassword == null || bootstrapPassword.isBlank()) return;
        if (!repository.existsByUsername(bootstrapUsername)) {
            repository.save(new AuthUser(bootstrapUsername, passwordEncoder.encode(bootstrapPassword)));
        }
    }

    @Override
    @Transactional(readOnly = true)
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        AuthUser user = repository.findByUsername(username)
                .filter(AuthUser::active)
                .orElseThrow(() -> new UsernameNotFoundException("User not found"));
        return new LocalLoginUser(user);
    }

    @Transactional(readOnly = true)
    List<AuthUserView> list() { return repository.findAllByOrderByUsernameAsc().stream().map(AuthUserView::from).toList(); }

    @Transactional
    AuthUserView create(String username, String password) {
        if (repository.existsByUsername(username))
            throw SummerException.withMessage(IdentityReturnCode.USER_CONFLICT, "Username already exists");
        AuthUser user;
        try {
            user = repository.save(new AuthUser(username, passwordEncoder.encode(password)));
            // Surface a concurrent unique-key conflict inside this operation, before transaction commit.
            repository.flush();
        } catch (org.springframework.dao.DataIntegrityViolationException conflict) {
            throw SummerException.withMessage(IdentityReturnCode.USER_CONFLICT, "Username already exists", conflict);
        }
        customers.enrollNewAccount(user.getId(), user.username());
        return AuthUserView.from(user);
    }

    @Transactional
    AuthUserView setActive(String username, boolean active) {
        AuthUser user = repository.lockByUsername(username).orElseThrow(() -> new UsernameNotFoundException("User not found"));
        user.active(active);
        return AuthUserView.from(user);
    }

    @Transactional(readOnly = true)
    PersonalProfile<SelfProfileDetails> profile(String username) {
        return selfProfile(requireActive(repository.findByUsername(username)));
    }

    @Transactional
    PersonalProfile<SelfProfileDetails> saveProfile(String username, PersonalDetails details, FieldValues fields) {
        var user = requireActive(repository.lockByUsername(username));
        user.personalDetails(details);
        // An omitted field from an older client preserves the saved value. JSON null clears it.
        if (fields.contains("gender")) {
            String gender = fields.get("gender", String.class);
            if (gender != null && !gender.equals(user.profileGender()) && !options.selectableGender(gender))
                throw SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, "请选择有效的性别选项");
            user.profileGender(gender);
        }
        if (fields.contains("birthday")) user.profileBirthday(parseBirthday(fields.get("birthday", String.class)));
        return selfProfile(user);
    }

    private static LocalDate parseBirthday(String value) {
        if (value == null) return null;
        try {
            var date = LocalDate.parse(value);
            if (date.getYear() >= 1000 && !date.isAfter(LocalDate.now())) return date;
        } catch (DateTimeParseException invalid) {
            throw SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, "请输入有效的生日日期", invalid);
        }
        throw SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, "生日须在 1000-01-01 至今天之间");
    }

    private static PersonalProfile<SelfProfileDetails> selfProfile(AuthUser user) {
        var basic = user.personalDetails();
        var gender = user.profileGender();
        var birthday = user.profileBirthday();
        var details = basic == null && gender == null && birthday == null ? null : new SelfProfileDetails(
                basic == null ? null : basic.nickname(), basic == null ? null : basic.region(),
                basic == null ? null : basic.location(), basic == null ? null : basic.address(),
                basic == null ? null : basic.bio(), gender, birthday);
        return PersonalProfile.from(user, details);
    }

    @Transactional(readOnly = true)
    SecurityContacts securityContacts(String username) {
        return SecurityContacts.from(requireActive(repository.findByUsername(username)));
    }

    @Transactional
    SecurityContacts saveSecurityPhone(String username, String currentPassword, String phone) {
        var user = requireActive(repository.lockByUsername(username));
        requireCurrentPassword(user, currentPassword);
        user.securityPhone(phone);
        return SecurityContacts.from(user);
    }

    @Transactional
    SecurityContacts saveSecurityEmail(String username, String currentPassword, String email, String verificationCode) {
        var user = requireActive(repository.lockByUsername(username));
        requireCurrentPassword(user, currentPassword);
        if (email == null && user.twoStepEmailEnabled())
            throw SummerException.withMessage(CommonReturnCode.CONFLICT, "请先关闭邮箱两步验证，再移除安全邮箱");
        if (email != null) emailVerification.consume(user, email, verificationCode);
        user.securityEmail(email, email != null);
        return SecurityContacts.from(user);
    }

    SecurityEmailVerification.Delivery sendSecurityEmailCode(String username, String currentPassword, String email) {
        var user = requireActive(repository.findByUsername(username));
        requireCurrentPassword(user, currentPassword);
        return emailVerification.send(user, email);
    }

    @Transactional
    void changePassword(String username, String currentPassword, String newPassword) {
        var user = requireActive(repository.lockByUsername(username));
        requireCurrentPassword(user, currentPassword);
        if (currentPassword.equals(newPassword)) throw invalidPassword("请设置与当前密码不同的新密码");
        setPassword(user, newPassword);
    }

    @Transactional(readOnly = true)
    PersonalProfile<PersonalDetails> managedProfile(String username) {
        var user = requireExisting(repository.findByUsername(username));
        return PersonalProfile.from(user, user.personalDetails());
    }

    @Transactional
    PersonalProfile<PersonalDetails> saveManagedProfile(String username, PersonalDetails details) {
        var user = requireExisting(repository.lockByUsername(username));
        user.personalDetails(details);
        return PersonalProfile.from(user, details);
    }

    @Transactional(readOnly = true)
    SecurityContacts managedContacts(String username) {
        return SecurityContacts.from(requireExisting(repository.findByUsername(username)));
    }

    @Transactional
    SecurityContacts saveManagedContacts(String username, SecurityContacts contacts) {
        var user = requireExisting(repository.lockByUsername(username));
        user.securityPhone(contacts.securityPhone());
        if (!Objects.equals(user.securityEmail(), contacts.securityEmail())) {
            if (user.twoStepEmailEnabled())
                throw SummerException.withMessage(CommonReturnCode.CONFLICT, "该用户已开启邮箱两步验证，请由用户验证并修改安全邮箱");
            user.securityEmail(contacts.securityEmail(), false);
        }
        return SecurityContacts.from(user);
    }

    @Transactional
    void resetManagedPassword(String username, String newPassword) {
        var user = requireExisting(repository.lockByUsername(username));
        setPassword(user, newPassword);
    }

    private void setPassword(AuthUser user, String password) {
        if (password.getBytes(StandardCharsets.UTF_8).length > 72)
            throw invalidPassword("新密码的 UTF-8 编码不能超过 72 字节");
        user.changePassword(passwordEncoder.encode(password), UUID.randomUUID().toString());
    }

    static AuthUser requireExisting(Optional<AuthUser> user) {
        return user.orElseThrow(() -> SummerException.withMessage(CommonReturnCode.NOT_FOUND, "平台用户不存在"));
    }

    void requireCurrentPassword(AuthUser user, String currentPassword) {
        boolean matches;
        try {
            matches = passwordEncoder.matches(currentPassword, user.passwordHash());
        } catch (IllegalArgumentException invalid) {
            throw invalidPassword("当前密码不正确");
        }
        if (!matches) throw invalidPassword("当前密码不正确");
    }

    private static SummerException invalidPassword(String message) {
        return SummerException.withMessage(CommonReturnCode.INVALID_ARGUMENT, message);
    }

    static AuthUser requireActive(Optional<AuthUser> user) {
        return user.filter(AuthUser::active)
                .orElseThrow(() -> new AccessDeniedException("Active personal account required"));
    }

    // This revision belongs to the password hash that Spring actually verified.
    static final class LocalLoginUser extends User {
        private final String revision;

        LocalLoginUser(AuthUser user) {
            super(user.username(), user.passwordHash(), List.of());
            revision = user.credentialRevision();
        }

        String credentialRevision() { return revision; }
    }

    record PersonalProfile<T>(String username, Instant createdAt, T details) {
        static <T> PersonalProfile<T> from(AuthUser user, T details) {
            return new PersonalProfile<>(user.username(), user.getCreatedAt(), details);
        }
    }

    record SelfProfileDetails(String nickname, String region, String location, String address, String bio,
                              String gender, LocalDate birthday) {}

    record SecurityContacts(String securityPhone, String securityEmail, boolean securityEmailVerified) {
        @com.fasterxml.jackson.annotation.JsonCreator
        SecurityContacts(@com.fasterxml.jackson.annotation.JsonProperty("securityPhone") String phone,
                         @com.fasterxml.jackson.annotation.JsonProperty("securityEmail") String email) {
            this(phone, email, false);
        }

        static SecurityContacts from(AuthUser user) {
            return new SecurityContacts(user.securityPhone(), user.securityEmail(), user.securityEmailVerified());
        }

        @Override public String toString() { return "SecurityContacts[redacted]"; }
    }

    record AuthUserView(String username, boolean active) {
        static AuthUserView from(AuthUser user) { return new AuthUserView(user.username(), user.active()); }
    }
}

