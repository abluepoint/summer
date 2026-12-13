package com.abluepoint.summer.mvc.interceptor;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.annotation.FieldList;
import com.abluepoint.summer.mvc.annotation.FieldSource;
import com.abluepoint.summer.mvc.filter.CachedBodyHttpServletRequest;
import com.abluepoint.summer.mvc.validate.FieldValidationException;
import com.abluepoint.summer.mvc.validate.FieldValues;
import com.abluepoint.summer.mvc.validate.JsonStyle;
import com.abluepoint.summer.mvc.validate.StyleRegistry;
import com.abluepoint.summer.mvc.validate.Styles;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StructuredFieldTest {
    @Field(param = "value", name = "oldValue", sources = FieldSource.PATH, style = "text")
    @Field(param = "value", sources = FieldSource.JSON, style = "text")
    @FieldList(param = "groups", minSize = 0, items = @Field(param = "ids", style = "strings"))
    void update() {}

    private FieldValues validate(String body, boolean addQuery) throws Exception {
        var request = new MockHttpServletRequest("PUT", "/example/old");
        request.setContentType("application/json");
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("value", "old"));
        if (addQuery) request.addParameter("value", "other");
        var interceptor = new FieldValidationInterceptor(new StyleRegistry(Map.of(
                "text", Styles.string().nonBlank().build(),
                "strings", new JsonStyle("string array", n -> n.isArray() && n.valueStream().allMatch(JsonNode::isString))
        )), 100, new ObjectMapper());
        interceptor.preHandle(new CachedBodyHttpServletRequest(request), new MockHttpServletResponse(),
                new HandlerMethod(this, getClass().getDeclaredMethod("update")));
        return FieldValues.from(request);
    }

    @Test
    void pathAndBodyAreIndependentAndEmptyGroupsCanClearMembership() throws Exception {
        String body = "{\"value\":\"new\",\"groups\":[]}";
        assertThat(validate(body, false).asMap()).containsEntry("oldValue", "old").containsEntry("value", "new");
        assertThatThrownBy(() -> validate(body, true)).isInstanceOf(FieldValidationException.class);
        assertThatThrownBy(() -> validate("{\"groups\":[]}", false)).isInstanceOf(FieldValidationException.class);
    }

    @Test
    void validatesNestedArrayTypesAndUnknownProperties() throws Exception {
        validate("{\"value\":\"new\",\"groups\":[{\"ids\":[\"one\"]}]}", false);
        for (String invalid : new String[]{"{\"ids\":[1]}", "{\"ids\":{}}", "{\"ids\":[],\"unknown\":1}"}) {
            assertThatThrownBy(() -> validate("{\"value\":\"new\",\"groups\":[" + invalid + "]}", false))
                    .isInstanceOf(FieldValidationException.class);
        }
    }
}
