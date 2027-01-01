package com.abluepoint.summer.sample.validation;

import com.abluepoint.summer.mvc.validate.AbstractStyle;
import com.abluepoint.summer.mvc.validate.Style;
import com.abluepoint.summer.mvc.validate.Styles;
import com.abluepoint.summer.mvc.validate.JsonStyle;
import java.net.URI;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import java.util.Map;
import org.springframework.core.convert.ConversionException;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class RequestFieldStyles {
    @Bean Style pluginPage() { return Styles.integer().min(0).build(); }
    @Bean Style pluginSize() { return Styles.integer().range(1, 100).build(); }
    @Bean Style pluginVersion() { return Styles.longValue().min(1).build(); }
    @Bean Style pluginRecordId() {
        return Styles.string().matches(Pattern.compile("[A-Za-z0-9_-]{1,64}"), "记录标识").build();
    }
    @Bean Style pluginName() { return Styles.string().nonBlank().maxLength(120).build(); }
    @Bean Style pluginOption() {
        return Styles.string().matches(Pattern.compile("[a-z0-9][a-z0-9._-]{0,78}[a-z0-9]"), "字典选项").build();
    }
    @Bean Style pluginIdStyle() {
        return Styles.string().matches(Pattern.compile("[a-z][a-z0-9-]{2,119}"), "插件标识").build();
    }
    @Bean Style pluginDatabaseMode() { return Styles.string().oneOf("TABLE_PREFIX", "SCHEMA").build(); }
    @Bean Style pluginDatabasePrefix() {
        return Styles.string().matches(Pattern.compile("[a-z][a-z0-9_]{0,30}_"), "小写字母开头、下划线结尾的表前缀").build();
    }
    @Bean Style pluginDatabaseSchema() {
        return Styles.string().matches(Pattern.compile("[a-z][a-z0-9_]{0,47}"), "小写字母开头的 Schema 名称").build();
    }
    @Bean Style pluginDataSourceBean() {
        return Styles.string().matches(Pattern.compile("[a-zA-Z][a-zA-Z0-9_.-]{0,119}"), "数据源名称").build();
    }
    @Bean Style pluginDatabaseInitialize() { return Styles.bool().build(); }
    @Bean Style pluginFileContent() {
        return Styles.string().nonBlank().maxLength(349528).build();
    }
    @Bean Style pluginFileCategory() {
        return Styles.string().matches(Pattern.compile("[a-z][a-z0-9-]{1,63}"), "插件文件分类").build();
    }
    @Bean Style pluginFilePendingMinutes() { return Styles.integer().range(1, 1440).build(); }
    @Bean Style pluginFileRetentionDays() { return Styles.integer().range(1, 3650).build(); }


    @Bean
    Style requestTextStyle() {
        return Styles.string().build();
    }

    @Bean
    Style menuNavigationAreaStyle() {
        return Styles.string().oneOf("INHERIT", "BUSINESS", "SETTINGS").build();
    }

    @Bean Style menuGroupIdStyle() {
        return Styles.string().matches(Pattern.compile("[a-z0-9_-]{1,64}"), "菜单分组标识").build();
    }

    @Bean Style menuGroupNameStyle() { return Styles.string().nonBlank().maxLength(80).build(); }
    @Bean Style menuClientStyle() { return Styles.string().nonBlank().maxLength(80).build(); }
    @Bean Style menuGroupOrderStyle() { return Styles.integer().min(0).build(); }

    @Bean
    Style agentProjectPinnedStyle() {
        return Styles.bool().build();
    }

    @Bean
    Style agentCommandStepIdStyle() {
        return Styles.string().matches(Pattern.compile("[^\\p{Cc}\\s]{1,256}"), "命令步骤标识").build();
    }

    @Bean
    Style agentReadRevisionStyle() {
        return Styles.string().nonBlank().maxLength(256).build();
    }

    @Bean
    Style agentModelStyle() {
        return Styles.string().nonBlank().maxLength(256).build();
    }

    @Bean
    Style agentTurnFileIdStyle() {
        return Styles.string().matches(Pattern.compile("(?:file|input|upload)-[0-9a-f]{64}"), "会话文件标识").build();
    }

    @Bean
    Style agentImageIdStyle() {
        return Styles.string().matches(Pattern.compile("[A-Za-z0-9_-]{1,256}"), "生图记录标识").build();
    }

    @Bean
    Style agentEffortStyle() {
        return Styles.string().nonBlank().maxLength(256).build();
    }

    @Bean
    Style agentServiceTierStyle() {
        return Styles.string().nonBlank().maxLength(256).build();
    }

    @Bean
    Style agentPermissionPolicyStyle() {
        return Styles.string().oneOf("ASK", "AUTO_REVIEW", "FULL_ACCESS").build();
    }

    @Bean
    Style agentPromptStyle() {
        return Styles.string().nonBlank().maxLength(8000).build();
    }

    @Bean
    Style runtimeConnectionNameStyle() {
        return Styles.string().nonBlank().maxLength(120).build();
    }

    @Bean
    Style runtimeLocalDirectoryStyle() {
        // Interpret the syntax of the agent's path independently of the Summer host OS.
        return Styles.string().maxLength(4096).matches(java.util.regex.Pattern.compile(
                "(?:/|[A-Za-z]:[/\\\\]|\\\\\\\\)[^\\p{Cntrl}]*"), "Agent 本机绝对目录").build();
    }

    @Bean
    Style runtimeAppServerAddressStyle() {
        return Styles.string().maxLength(128).matches(java.util.regex.Pattern.compile("tcp://127\\.0\\.0\\.1:[0-9]{1,5}"),
                "App Server 桥接地址，例如 tcp://127.0.0.1:18674").build();
    }

    @Bean
    Style runtimeConnectionProviderStyle() {
        return Styles.string().oneOf("CODEX_APP_SERVER", "CLAUDE_AGENT_SDK", "DEEPSEEK_HARNESS", "OTHER").build();
    }

    @Bean
    Style runtimeMaxConcurrencyStyle() {
        return Styles.integer().range(1, 100).build();
    }

    @Bean
    Style runtimeConnectionEnabledStyle() {
        return Styles.bool().build();
    }

    @Bean
    Style applicationNameStyle() {
        return Styles.string().nonBlank().maxLength(64).build();
    }

    @Bean
    Style applicationDescriptionStyle() {
        return Styles.string().nonBlank().maxLength(200).build();
    }

    @Bean
    Style applicationAccessTypeStyle() {
        return Styles.string().oneOf("SERVICE", "USER_LOGIN", "PROXY").build();
    }

    @Bean
    Style applicationServicePathStyle() {
        return Styles.string().matches(java.util.regex.Pattern.compile("/apps/[a-z0-9][a-z0-9-]{0,63}"),
                "以 /apps/ 开头的应用服务路径").build();
    }

    @Bean
    Style applicationRedirectUrisStyle() {
        return Styles.string().maxLength(2048).build();
    }

    @Bean
    Style applicationIdStyle() {
        return Styles.string().matches(java.util.regex.Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"), "应用 ID").build();
    }

    @Bean
    Style applicationSecurityListStyle() {
        return Styles.string().maxLength(4096).build();
    }

    @Bean
    Style applicationServiceUrlStyle() {
        return new AbstractStyle(String.class, "an HTTP or HTTPS service URL of at most 2048 characters", Map.of()) {
            @Override
            public boolean validate(String value) {
                if (value == null || value.length() > 2048) return false;
                String address = value.strip();
                if (address.isEmpty()) return true;
                try {
                    URI uri = URI.create(address);
                    int port = uri.getPort();
                    return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                            && uri.getHost() != null && uri.getRawUserInfo() == null
                            && (port == -1 || (port > 0 && port <= 65535));
                } catch (IllegalArgumentException invalid) {
                    return false;
                }
            }

            @Override
            public String getTypedObject(String value) {
                return value.strip();
            }
        };
    }

    @Bean
    Style personalProfileTextStyle() {
        return Styles.string().maxLength(200).build();
    }

    @Bean
    Style personalProfileGenderStyle() {
        return Styles.string().oneOf("MALE", "FEMALE", "OTHER").build();
    }

    @Bean
    Style personalProfileBirthdayStyle() {
        return Styles.string().matches(java.util.regex.Pattern.compile("[1-9][0-9]{3}-[0-9]{2}-[0-9]{2}"), "YYYY-MM-DD").build();
    }

    @Bean
    Style personalSecurityEmailStyle() {
        return Styles.string().email().maxLength(200).build();
    }

    @Bean
    Style personalSecurityEmailCodeStyle() {
        return Styles.string().matches(java.util.regex.Pattern.compile("[0-9]{6}"), "6 位数字").build();
    }

    @Bean
    Style personalTwoStepEnabledStyle() {
        return Styles.bool().build();
    }

    @Bean
    Style loginLogKeywordStyle() {
        return Styles.string().maxLength(200).build();
    }

    @Bean
    Style loginLogResultStyle() {
        return Styles.string().oneOf("SUCCESS", "FAILURE").build();
    }

    @Bean
    Style messageKeywordStyle() {
        return Styles.string().maxLength(128).build();
    }

    @Bean
    Style interfaceResourceIdStyle() {
        return Styles.string().nonBlank().maxLength(96).build();
    }

    @Bean
    Style interfaceLogActionStyle() {
        return Styles.string().nonBlank().maxLength(80)
                .matches(Pattern.compile("[^\\p{Cc}\\p{Zl}\\p{Zp}]+"), "操作名称不能包含控制字符").build();
    }

    @Bean
    Style interfaceLogVersionStyle() {
        return Styles.longValue().min(0).build();
    }

    @Bean
    Style messageTitleStyle() {
        return Styles.string().nonBlank().maxLength(160).build();
    }

    @Bean
    Style messageContentStyle() {
        return Styles.string().nonBlank().maxLength(4000).build();
    }

    @Bean
    Style messagePageStyle() {
        return Styles.integer().min(0).build();
    }

    @Bean
    Style messageIdStyle() {
        return Styles.longValue().min(1).build();
    }

    @Bean
    Style loginLogPageStyle() {
        return Styles.integer().min(0).build();
    }

    @Bean
    Style loginLogSizeStyle() {
        return Styles.integer().range(1, 100).build();
    }

    @Bean
    Style personalSecurityPhoneStyle() {
        return Styles.string().matches(java.util.regex.Pattern.compile("\\+?[0-9]{7,15}"), "7 至 15 位数字，可带 +").build();
    }

    @Bean
    Style identityNumberStyle() {
        return Styles.string().matches(java.util.regex.Pattern.compile("[0-9]{17}[0-9Xx]"), "18 位身份证号码").build();
    }

    @Bean
    Style identityReviewTextStyle() {
        return Styles.string().nonBlank().maxLength(500).build();
    }

    @Bean
    Style identityReviewRevisionStyle() {
        return Styles.longValue().min(1).build();
    }

    @Bean
    Style identityDocumentSideStyle() {
        return Styles.string().oneOf("portrait", "emblem").build();
    }

    @Bean
    Style enterpriseAreaLevelStyle() {
        return Styles.string().oneOf("1", "2", "3").build();
    }

    @Bean
    Style familyNameStyle() {
        return Styles.string().nonBlank().maxLength(80).build();
    }

    @Bean
    Style familyActionStyle() {
        return Styles.string().oneOf("NICKNAME", "LEAVE", "ACCEPT_TRANSFER", "DECLINE_TRANSFER",
                "RENAME", "INVITE", "REVOKE", "REMOVE", "PROMOTE", "DEMOTE", "TRANSFER",
                "CANCEL_TRANSFER", "DISSOLVE").build();
    }

    @Bean
    Style familyResponseStyle() {
        return Styles.string().oneOf("ACCEPT", "DECLINE").build();
    }

    @Bean
    Style enterpriseNameStyle() {
        return Styles.string().nonBlank().maxLength(200).build();
    }

    @Bean
    Style enterpriseCreditCodeStyle() {
        return Styles.string().matches(java.util.regex.Pattern.compile("[0-9ABCDEFGHJKLMNPQRTUWXY]{18}"), "18位统一社会信用代码").build();
    }

    @Bean
    Style enterpriseDateStyle() {
        return Styles.string().matches(java.util.regex.Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}"), "YYYY-MM-DD").build();
    }

    @Bean
    Style fileUploadIdStyle() {
        return Styles.string().matches(java.util.regex.Pattern.compile("[a-f0-9]{32}"), "a 128-bit upload ID").build();
    }

    @Bean
    Style fileKeyStyle() {
        return Styles.string().maxLength(1024).build();
    }

    @Bean
    Style fileStoragePolicyRevisionStyle() {
        return Styles.longValue().min(0).build();
    }

    @Bean
    Style systemNameStyle() {
        return Styles.string().nonBlank().maxLength(64).build();
    }

    @Bean
    Style systemFilingInformationStyle() {
        return Styles.string().maxLength(200).build();
    }

    @Bean
    Style systemLogoRemovalStyle() {
        return Styles.bool().build();
    }

    @Bean
    Style fileRepositoryNameStyle() {
        return Styles.string().nonBlank().maxLength(100).build();
    }

    @Bean
    Style s3AccessKeyIdStyle() {
        return Styles.string().nonBlank().maxLength(256).build();
    }

    @Bean
    Style s3SecretAccessKeyStyle() {
        return Styles.string().nonBlank().maxLength(512).build();
    }

    @Bean
    Style fileRepositoryIdStyle() {
        return Styles.string().matches(java.util.regex.Pattern.compile("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}"), "a repository UUID").build();
    }

    @Bean
    Style projectFileTenantIdStyle() {
        return Styles.string().matches(java.util.regex.Pattern.compile("[A-Za-z0-9_-]{1,64}"), "租户 ID").build();
    }

    @Bean
    Style projectFileUuidStyle() {
        return Styles.string().matches(java.util.regex.Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"), "UUID").build();
    }

    @Bean
    Style projectFileMemberAccessStyle() {
        return Styles.string().oneOf("READ", "WRITE").build();
    }

    @Bean
    Style fileRepositoryPathStyle() {
        return Styles.string().nonBlank().maxLength(128).build();
    }

    @Bean
    Style fileRepositoryTypeStyle() {
        return Styles.string().oneOf("LOCAL", "S3").build();
    }

    @Bean
    Style requestIntegerStyle() {
        return Styles.integer().build();
    }

    @Bean
    Style requestLongStyle() {
        return Styles.longValue().build();
    }

    @Bean
    Style requestIntegerParameterStyle() {
        return new MvcParameterStyle(Integer.class, "an integer");
    }

    @Bean
    Style requestLongParameterStyle() {
        return new MvcParameterStyle(Long.class, "a long integer");
    }

    @Bean
    Style platformDepartmentIdStyle() {
        return Styles.string().nonBlank().maxLength(64).build();
    }

    @Bean
    Style platformAccountNameStyle() {
        return Styles.string().nonBlank().maxLength(128).build();
    }

    @Bean
    Style accountPasswordStyle() {
        return Styles.string().nonBlank().minLength(12).maxLength(200).build();
    }

    @Bean
    Style personalCurrentPasswordStyle() {
        return Styles.string().nonBlank().maxLength(200).build();
    }

    @Bean
    Style personalNewPasswordStyle() {
        return Styles.string().nonBlank().minLength(12).maxLength(72).build();
    }

    @Bean
    Style sessionReferenceStyle() {
        return Styles.string().matches(java.util.regex.Pattern.compile("[a-f0-9]{64}"), "a session reference").build();
    }

    @Bean
    Style deviceFingerprintStyle() {
        return Styles.string().matches(java.util.regex.Pattern.compile("[a-f0-9]{64}"), "a device fingerprint").build();
    }

    @Bean
    Style platformDirectoryTextStyle() {
        return Styles.string().maxLength(200).build();
    }

    @Bean
    Style groupDescriptionStyle() {
        return Styles.string().maxLength(500).build();
    }

    @Bean
    Style groupEditOperationStyle() {
        return Styles.string().oneOf("DETAILS", "ROLES").build();
    }

    @Bean
    Style platformDepartmentOrderStyle() {
        return Styles.integer().min(0).build();
    }

    @Bean
    Style platformMembershipActionStyle() {
        return Styles.string().oneOf("JOIN", "LEAVE", "PRIMARY", "LEADER", "CLEAR_LEADER", "TRANSFER").build();
    }

    @Bean
    Style ignoredCatalogSecretStyle() {
        return new AbstractStyle(String.class, "a string", Map.of()) {
            @Override
            public boolean validate(String value) {
                return value != null;
            }

            @Override
            public Object getTypedObject(String value) {
                return null; // Never copy discarded credentials into FieldValues.
            }
        };
    }

    @Bean
    Style requestObjectStyle() {
        return new JsonStyle("a JSON object", JsonNode::isObject);
    }

    @Bean
    Style requestStringsStyle() {
        return new JsonStyle("a string array", node -> node.isArray()
                && node.valueStream().allMatch(JsonNode::isString));
    }

    @Bean
    Style requestLongsStyle() {
        return new JsonStyle("an integer array", node -> node.isArray()
                && node.valueStream().allMatch(item -> item.isIntegralNumber() && item.canConvertToLong()));
    }

    @Bean
    Style dictionaryValuesStyle() {
        return new JsonStyle("up to 500 dictionary values", node -> node.isArray() && node.size() <= 500
                && node.valueStream().allMatch(item -> item.isString()
                        && !item.asString().isEmpty() && item.asString().length() <= 80));
    }

    @Bean
    Style requestScalarStyle() {
        return new JsonStyle("a string, number or boolean", node -> node.isString() || node.isNumber() || node.isBoolean());
    }

    @Bean
    Style mvcBooleanParameterStyle() {
        return new MvcParameterStyle(Boolean.class, "a boolean");
    }

    @Bean
    Style memberPageStyle() {
        return new MvcParameterStyle(Integer.class, "a non-negative page", 0, Integer.MAX_VALUE);
    }

    @Bean
    Style memberPageSizeStyle() {
        return new MvcParameterStyle(Integer.class, "a page size between 1 and 200", 1, 200);
    }

    @Bean
    Style requiredTextStyle() {
        return Styles.string().nonBlank().build();
    }

    @Bean
    Style nonnegativeRevisionStyle() {
        return Styles.longValue().min(0).build();
    }

    @Bean
    Style requestDecimalStyle() {
        return Styles.decimal().build();
    }

    @Bean
    Style businessNameStyle() {
        return Styles.string().nonBlank().maxLength(200).build();
    }

    @Bean
    Style roleCodeStyle() {
        return Styles.string().nonBlank().maxLength(96).build();
    }

    @Bean
    Style recordIdStyle() {
        return Styles.string().nonBlank().maxLength(96).build();
    }

    @Bean
    Style recordNoteStyle() {
        return Styles.string().nonBlank().maxLength(200).build();
    }

    @Bean
    Style activeStatusStyle() {
        return Styles.string().oneOf("ACTIVE", "DISABLED").build();
    }

    @Bean
    Style permissionTypeStyle() {
        return Styles.string().oneOf("BUSINESS", "INTERFACE", "MENU", "DATA").build();
    }

    @Bean
    Style scopePresetStyle() {
        return Styles.string().oneOf("SELF", "TENANT_ALL", "DEPARTMENT", "DEPARTMENT_AND_DESCENDANTS",
                "SPECIFIED_DEPARTMENTS", "PLATFORM_ALL_DEPARTMENTS", "PLATFORM_PRIMARY_SUBTREE",
                "PLATFORM_SPECIFIED_SUBTREES").build();
    }

    @Bean
    Style permissionAccessStyle() {
        return Styles.string().oneOf("PUBLIC", "AUTHENTICATED", "AUTHORIZED").build();
    }

    @Bean
    Style retentionDaysStyle() {
        return Styles.integer().range(1, 365).build();
    }

    @Bean
    Style taskRetriesStyle() {
        return Styles.integer().range(0, 10).build();
    }

    @Bean
    Style taskTimeoutStyle() {
        return Styles.longValue().range(1000, 300000).build();
    }

    @Bean
    Style messageTtlStyle() {
        return Styles.integer().range(1, 86400).build();
    }

    @Bean
    Style realtimeMessageIdStyle() {
        return Styles.string().matches(Pattern.compile("[A-Za-z0-9._:-]{1,128}"), "a message ID").build();
    }

    @Bean
    Style dictionarySortStyle() {
        return Styles.integer().min(0).build();
    }

    @Bean
    Style dictionaryDescriptionStyle() {
        return Styles.string().maxLength(2000).build();
    }

    // Use the same conversion as MVC for leading zeros, signs and empty/defaulted parameters.
    private static final class MvcParameterStyle extends AbstractStyle {
        private final long min;
        private final long max;

        MvcParameterStyle(Class<?> type, String description) {
            this(type, description, Long.MIN_VALUE, Long.MAX_VALUE);
        }

        MvcParameterStyle(Class<?> type, String description, long min, long max) {
            super(type, description, Map.of());
            this.min = min;
            this.max = max;
        }

        @Override
        public boolean validate(String value) {
            if (value == null) return false;
            try {
                Object parsed = getTypedObject(value);
                return !(parsed instanceof Number n) || (n.longValue() >= min && n.longValue() <= max);
            } catch (ConversionException invalid) {
                return false;
            }
        }

        @Override
        public Object getTypedObject(String value) {
            return DefaultConversionService.getSharedInstance().convert(value, getParamType());
        }
    }
}
