package com.abluepoint.summer.sample.identity;

import com.abluepoint.summer.data.jpa.entity.BaseLongEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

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
    @Column(length = 16)
    private String securityPhone;
    @Column(length = 200)
    private String securityEmail;

    protected AuthUser() {}
    AuthUser(String username, String passwordHash) {
        this.username = username;
        this.passwordHash = passwordHash;
    }
    String username() { return username; }
    String passwordHash() { return passwordHash; }
    String credentialRevision() { return credentialRevision; }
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
    String securityPhone() { return securityPhone; }
    void securityPhone(String value) { securityPhone = value; }
    String securityEmail() { return securityEmail; }
    void securityEmail(String value) { securityEmail = value; }
    void avatar(String repositoryId, String key) {
        avatarRepositoryId = repositoryId;
        avatarKey = key;
    }
}
