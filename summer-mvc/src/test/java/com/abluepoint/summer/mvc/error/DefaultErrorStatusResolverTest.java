package com.abluepoint.summer.mvc.error;

import com.abluepoint.summer.common.error.CommonReturnCode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultErrorStatusResolverTest {

    private final DefaultErrorStatusResolver resolver = new DefaultErrorStatusResolver();

    @Test
    void mapsErrorCategoriesWithoutParsingReturnCodeStrings() {
        assertThat(resolver.resolve(CommonReturnCode.INVALID_ARGUMENT)).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resolver.resolve(CommonReturnCode.UNAUTHORIZED)).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resolver.resolve(CommonReturnCode.FORBIDDEN)).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(resolver.resolve(CommonReturnCode.NOT_FOUND)).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resolver.resolve(CommonReturnCode.CONFLICT)).isEqualTo(HttpStatus.CONFLICT);
        assertThat(resolver.resolve(CommonReturnCode.INTERNAL_ERROR)).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    }
}
