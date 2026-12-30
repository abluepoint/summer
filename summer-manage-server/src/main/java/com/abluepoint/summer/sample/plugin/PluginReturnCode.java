package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

enum PluginReturnCode implements ReturnCode {
    INVALID(12101, "SAMPLE_PLUGIN_INVALID", "The plugin request is invalid", ErrorCategory.INVALID_ARGUMENT),
    UNTRUSTED(32102, "SAMPLE_PLUGIN_UNTRUSTED", "The uploaded package is missing or does not match the plugin", ErrorCategory.CONFLICT),
    INCOMPATIBLE(32103, "SAMPLE_PLUGIN_INCOMPATIBLE", "The plugin is incompatible with the supported contract", ErrorCategory.CONFLICT);

    private final int code;
    private final String messageKey;
    private final String message;
    private final ErrorCategory category;

    PluginReturnCode(int code, String messageKey, String message, ErrorCategory category) {
        this.code = code;
        this.messageKey = messageKey;
        this.message = message;
        this.category = category;
    }

    @Override public int code() { return code; }
    @Override public String messageKey() { return messageKey; }
    @Override public String defaultMessage() { return message; }
    @Override public ErrorCategory category() { return category; }
}
