package com.abluepoint.summer.sample.mail;

import com.abluepoint.summer.mvc.validate.Style;
import com.abluepoint.summer.mvc.validate.Styles;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class MailTemplateStyles {
    static final int MAX_CONTENT_LENGTH = 1_000_000;
    private static final Pattern SINGLE_LINE = Pattern.compile("[^\\p{Cc}\\p{Zl}\\p{Zp}]+");

    @Bean Style mailTemplateName() {
        return Styles.string().nonBlank().maxLength(100).matches(SINGLE_LINE, "a single-line name").build();
    }

    @Bean Style mailTemplateCode() {
        return Styles.string().maxLength(64)
                .matches(Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9_-]*"), "letters, digits, underscores or hyphens")
                .build();
    }

    @Bean Style mailTemplateSubject() {
        return Styles.string().nonBlank().maxLength(255).matches(SINGLE_LINE, "a single-line subject").build();
    }

    @Bean Style mailTemplateContent() {
        return Styles.string().nonBlank().maxLength(MAX_CONTENT_LENGTH).build();
    }
}
