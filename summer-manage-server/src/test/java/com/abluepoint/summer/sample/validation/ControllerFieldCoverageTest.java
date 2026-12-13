package com.abluepoint.summer.sample.validation;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.mvc.annotation.FieldList;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import static org.assertj.core.api.Assertions.assertThat;

class ControllerFieldCoverageTest {
    @Test
    void mappedInputsHaveDeclaredFields() throws Exception {
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Controller.class));
        var missing = new ArrayList<String>();
        int inspected = 0;
        for (var bean : scanner.findCandidateComponents("com.abluepoint.summer.sample")) {
            var type = Class.forName(bean.getBeanClassName(), false, getClass().getClassLoader());
            if (type.isMemberClass() || type.getName().contains(".testsupport.")) continue;
            for (var method : type.getDeclaredMethods()) {
                if (!AnnotatedElementUtils.hasAnnotation(method, RequestMapping.class)) continue;
                // Authorization servers may append extension parameters to the OAuth redirect.
                if (type.getSimpleName().equals("BffSessionController") && method.getName().equals("callback")) continue;
                String handler = type.getSimpleName() + "." + method.getName();
                var names = new HashSet<String>();
                AnnotatedElementUtils.getMergedRepeatableAnnotations(method, Field.class)
                        .forEach(field -> names.add(field.param()));
                AnnotatedElementUtils.getMergedRepeatableAnnotations(method, FieldList.class)
                        .forEach(list -> names.add(list.param()));
                for (var parameter : method.getParameters()) {
                    var path = parameter.getAnnotation(PathVariable.class);
                    var query = parameter.getAnnotation(RequestParam.class);
                    if (path == null && query == null && !parameter.isAnnotationPresent(RequestBody.class)) continue;
                    inspected++;
                    if (names.isEmpty()) missing.add(handler);
                    else if ((path != null || query != null) && !Map.class.isAssignableFrom(parameter.getType())) {
                        String key = path != null ? path.value() : query.value();
                        if (key.isEmpty()) key = path != null ? path.name() : query.name();
                        if (key.isEmpty()) key = parameter.getName();
                        if (!names.contains(key)) missing.add(handler + "." + key);
                    }
                }
            }
        }
        assertThat(inspected).isPositive();
        assertThat(missing).isEmpty();
    }
}
