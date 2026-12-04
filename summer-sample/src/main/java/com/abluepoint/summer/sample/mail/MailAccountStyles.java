package com.abluepoint.summer.sample.mail;

import com.abluepoint.summer.mvc.validate.Style;
import com.abluepoint.summer.mvc.validate.Styles;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class MailAccountStyles {
    private static final String HOST_LABEL = "[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?";

    @Bean Style mailAccountEmail() { return Styles.string().email().maxLength(254).build(); }
    @Bean Style mailAccountSearch() { return Styles.string().maxLength(254).build(); }
    @Bean Style mailAccountUsername() { return Styles.string().nonBlank().maxLength(255).build(); }
    @Bean Style mailAccountPassword() { return Styles.string().nonBlank().maxLength(1024).build(); }
    @Bean Style mailAccountHost() {
        return Styles.string().maxLength(253)
                .matches(Pattern.compile(HOST_LABEL + "(?:\\." + HOST_LABEL + ")*\\.?"), "an SMTP hostname")
                .build();
    }
    @Bean Style mailAccountPort() { return Styles.integer().range(1, 65535).build(); }
    @Bean Style mailAccountBoolean() { return Styles.bool().build(); }
    @Bean Style mailAccountRemark() { return Styles.string().maxLength(500).build(); }
    @Bean Style mailAccountSenderDisplayName() {
        return Styles.string().maxLength(100)
                .matches(Pattern.compile("[^\\p{Cc}\\p{Zl}\\p{Zp}]*"), "a single-line sender name")
                .build();
    }
    @Bean Style mailAccountId() { return Styles.integer().min(1).build(); }
    @Bean Style mailAccountPositiveLong() { return Styles.longValue().min(1).build(); }
    @Bean Style mailAccountPage() { return Styles.integer().min(0).build(); }
    @Bean Style mailAccountPageSize() { return Styles.integer().range(1, 100).build(); }
    @Bean Style mailSendRecordStatus() {
        return Styles.string().oneOf("ACCEPTED", "FAILED", "UNCONFIRMED").build();
    }
}
