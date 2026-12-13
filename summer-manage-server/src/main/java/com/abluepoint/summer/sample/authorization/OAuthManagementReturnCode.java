package com.abluepoint.summer.sample.authorization;

import com.abluepoint.summer.common.error.ErrorCategory;
import com.abluepoint.summer.common.error.ReturnCode;

public enum OAuthManagementReturnCode implements ReturnCode {
    CLIENT_EXISTS(30601, "SUMMER_OAUTH_CLIENT_EXISTS", "Client ID already exists", ErrorCategory.CONFLICT),
    CLIENT_NOT_FOUND(30602, "SUMMER_OAUTH_CLIENT_NOT_FOUND", "Client was not found", ErrorCategory.NOT_FOUND),
    CLIENT_INVALID(10603, "SUMMER_OAUTH_CLIENT_INVALID", "Client metadata is invalid", ErrorCategory.INVALID_ARGUMENT),
    APPLICATION_NOT_FOUND(30604, "SUMMER_APPLICATION_PROFILE_NOT_FOUND", "Application was not found", ErrorCategory.NOT_FOUND),
    APPLICATION_CONFIGURED(30605, "SUMMER_APPLICATION_ALREADY_CONFIGURED", "Application already has an OAuth client", ErrorCategory.CONFLICT),
    SERVICE_PATH_EXISTS(30606, "APPLICATION_SERVICE_PATH_EXISTS", "应用服务路径已被使用", ErrorCategory.CONFLICT),
    CONSENT_NOT_FOUND(30607, "SUMMER_OAUTH_CONSENT_NOT_FOUND", "Authorization consent was not found", ErrorCategory.NOT_FOUND);

    private final int code;
    private final String messageKey;
    private final String defaultMessage;
    private final ErrorCategory category;

    OAuthManagementReturnCode(int code, String messageKey, String defaultMessage, ErrorCategory category) {
        this.code = code;
        this.messageKey = messageKey;
        this.defaultMessage = defaultMessage;
        this.category = category;
    }

    public int code() { return code; }
    public String messageKey() { return messageKey; }
    public String defaultMessage() { return defaultMessage; }
    public ErrorCategory category() { return category; }
}
