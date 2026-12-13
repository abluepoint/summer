package com.abluepoint.summer.sample.mail;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "summer_mail_template")
class MailTemplateEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;
    private String name;
    @Column(unique = true)
    private String code;
    @Column(name = "mail_account_id")
    private int accountId;
    private String senderName;
    private String subject;
    @Column(columnDefinition = "MEDIUMTEXT")
    private String content = "";
    private long version;

    protected MailTemplateEntity() {}

    void edit(MailTemplates.Settings settings) {
        version++;
        name = settings.name();
        code = settings.code();
        accountId = settings.accountId();
        senderName = settings.senderName();
        subject = settings.subject();
    }

    void content(String html) { content = html; }
    long version() { return version; }
    int id() { return id; }
}
