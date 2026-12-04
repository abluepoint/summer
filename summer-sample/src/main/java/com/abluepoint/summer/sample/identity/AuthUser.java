package com.abluepoint.summer.sample.identity;

import com.abluepoint.summer.data.jpa.entity.BaseLongEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDate;

@Entity
@Table(name = "summer_auth_user", uniqueConstraints = @UniqueConstraint(name = "uk_summer_auth_user_username", columnNames = "username"))
class AuthUser extends BaseLongEntity {
    @Column(nullable = false, length = 128)
    private String username;
    @Column(nullable = false, length = 255)
    private String passwordHash;
    @Column(length = 36)
    private String credentialRevision;
    @Column(nullable = false)
    private boolean active = true;
    @Column(length = 36)
    private String avatarRepositoryId;
    @Column(length = 1024)
    private String avatarKey;
    @Embedded
    private PersonalDetails personalDetails;
    @Column(name = "profile_gender", length = 8)
    private String profileGender;
    @Column(name = "profile_birthday")
    private LocalDate profileBirthday;
    @Column(length = 16)
    private String securityPhone;
    @Column(length = 200)
    private String securityEmail;
    @Column(nullable = false)
    private boolean securityEmailVerified;
    @Column(nullable = false)
    private boolean twoStepEmailEnabled;
    @Column(length = 255)
    private String twoStepTotpCipher;
    private Long twoStepTotpLastCounter;

    protected AuthUser() {}
    AuthUser(String username, String passwordHash) {
        this.username = username;
        this.passwordHash = passwordHash;
    }
    String username() { return username; }
    String passwordHash() { return passwordHash; }
    String credentialRevision() { return credentialRevision; }
    void credentialRevision(String revision) { credentialRevision = revision; }
    void changePassword(String hash, String revision) {
        passwordHash = hash;
        credentialRevision = revision;
    }
    boolean active() { return active; }
    void active(boolean value) { active = value; }
    String avatarRepositoryId() { return avatarRepositoryId; }
    String avatarKey() { return avatarKey; }
    PersonalDetails personalDetails() { return personalDetails; }
    void personalDetails(PersonalDetails value) { personalDetails = value; }
    String profileGender() { return profileGender; }
    void profileGender(String value) { profileGender = value; }
    LocalDate profileBirthday() { return profileBirthday; }
    void profileBirthday(LocalDate value) { profileBirthday = value; }
    String securityPhone() { return securityPhone; }
    void securityPhone(String value) { securityPhone = value; }
    String securityEmail() { return securityEmail; }
    boolean securityEmailVerified() { return securityEmailVerified; }
    void securityEmail(String value, boolean verified) {
        securityEmail = value;
        securityEmailVerified = verified;
    }
    boolean twoStepEmailEnabled() { return twoStepEmailEnabled; }
    void twoStepEmailEnabled(boolean enabled) { twoStepEmailEnabled = enabled; }
    String twoStepTotpCipher() { return twoStepTotpCipher; }
    Long twoStepTotpLastCounter() { return twoStepTotpLastCounter; }
    void twoStepTotpLastCounter(long counter) { twoStepTotpLastCounter = counter; }
    void twoStepTotp(String cipher, Long counter) {
        twoStepTotpCipher = cipher;
        twoStepTotpLastCounter = counter;
    }
    void avatar(String repositoryId, String key) {
        avatarRepositoryId = repositoryId;
        avatarKey = key;
    }
}
