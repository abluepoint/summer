package com.abluepoint.summer.common.message;

import com.abluepoint.summer.common.error.ReturnCode;
import org.springframework.context.MessageSource;

import java.util.Locale;
import java.util.Objects;

public final class SpringMessageResolver implements MessageResolver {

    private final MessageSource messageSource;

    public SpringMessageResolver(MessageSource messageSource) {
        this.messageSource = Objects.requireNonNull(messageSource, "messageSource");
    }

    @Override
    public String resolve(ReturnCode returnCode, Object[] arguments, Locale locale) {
        return messageSource.getMessage(
                returnCode.messageKey(),
                arguments,
                returnCode.defaultMessage(),
                locale == null ? Locale.getDefault() : locale
        );
    }
}
