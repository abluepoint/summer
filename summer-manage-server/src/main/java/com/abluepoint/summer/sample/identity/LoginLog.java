package com.abluepoint.summer.sample.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "summer_login_log")
class LoginLog {
    enum Result { SUCCESS, FAILURE }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false, length = 24)
    private String loginType = "ACCOUNT";
    @Column(length = 128)
    private String username;
    @Column(length = 64)
    private String loginAddress;
    @Column(length = 512)
    private String browser;
    @Enumerated(EnumType.STRING)
    @Column(name = "login_result", nullable = false, length = 12)
    private Result result;
    @Column(nullable = false)
    private Instant loginDate;

    protected LoginLog() {}

    LoginLog(String username, String loginAddress, String browser, Result result, Instant loginDate) {
        this.username = username;
        this.loginAddress = loginAddress;
        this.browser = browser;
        this.result = result;
        this.loginDate = loginDate;
    }

    Long id() { return id; }
    String loginType() { return loginType; }
    String username() { return username; }
    String loginAddress() { return loginAddress; }
    String browser() { return browser; }
    Result result() { return result; }
    Instant loginDate() { return loginDate; }
}
