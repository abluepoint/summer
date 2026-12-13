package com.abluepoint.summer.sample.architecture;

import com.abluepoint.summer.common.error.ReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.mvc.validate.FieldValidationException;
import org.junit.jupiter.api.Test;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import static org.assertj.core.api.Assertions.assertThat;

class ExceptionArchitectureTest {
    @Test
    void ownedThrowableDefinitionsAreOnlySummerExceptionAndApprovedFieldValidation() throws Exception {
        var result = inspectProductionTypes();
        assertThat(result.ownedTypes()).contains(SummerException.class.getName(), FieldValidationException.class.getName());
        assertThat(result.violations()).as("Owned Throwable definitions outside the explicit architecture allowlist").isEmpty();
    }

    @Test
    void numericCodesAndMessageKeysIdentifyTheSameFailureAcrossModules() throws Exception {
        var keys = new HashMap<Integer, String>();
        var numbers = new HashMap<String, Integer>();
        for (String name : inspectProductionTypes().ownedTypes()) {
            Class<?> type = Class.forName(name, false, getClass().getClassLoader());
            if (!type.isEnum() || !ReturnCode.class.isAssignableFrom(type)) continue;
            for (Object entry : type.getEnumConstants()) {
                ReturnCode value = (ReturnCode) entry;
                assertThat(value.category().accepts(value.code()))
                        .as("%s.%s code %d must match %s", name, entry, value.code(), value.category()).isTrue();
                assertThat(value.messageKey()).as(name).isNotBlank();
                // Several modules deliberately share the same idempotency conflict.
                assertThat(keys.computeIfAbsent(value.code(), ignored -> value.messageKey()))
                        .as("%s code %d", name, value.code()).isEqualTo(value.messageKey());
                assertThat(numbers.computeIfAbsent(value.messageKey(), ignored -> value.code()))
                        .as("%s key %s", name, value.messageKey()).isEqualTo(value.code());
            }
        }
        assertThat(keys).containsEntry(10000, "SUMMER_INVALID_ARGUMENT")
                .containsEntry(30002, "SUMMER_IDEMPOTENCY_CONFLICT");
    }

    private CompiledExceptionPolicy.Result inspectProductionTypes() throws Exception {
        String supplied = System.getProperty("summer.architecture.productionClasses");
        assertThat(supplied).as("Gradle must supply actual main class directories").isNotBlank();
        var outputs = Arrays.stream(supplied.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator)))
                .map(Path::of).toList();
        return CompiledExceptionPolicy.inspect(outputs, getClass().getClassLoader());
    }
}
