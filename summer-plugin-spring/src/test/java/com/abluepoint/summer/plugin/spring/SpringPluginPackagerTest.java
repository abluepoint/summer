package com.abluepoint.summer.plugin.spring;

import com.abluepoint.summer.mvc.annotation.Field;
import com.abluepoint.summer.plugin.spring.api.SpringPluginPackager;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

class SpringPluginPackagerTest {
    private byte[] compile(Class<?>... types) {
        return SpringPluginPackager.generate("{}".getBytes(StandardCharsets.UTF_8), List.of(types));
    }

    @RestController @RequestMapping("/assets")
    static class Assets {
        @Field(param = "name", style = "pluginName")
        @GetMapping("/list")
        public List<String> list(String name) { return List.of(name); }

        @Field(param = "id", style = "pluginRecordId")
        @Field(param = "page", style = "pluginPage", required = false)
        @RequestMapping(path = "/{id}", method = RequestMethod.DELETE)
        public String delete(@PathVariable("id") String item, @RequestParam(name = "page", required = false) Integer page) {
            return item;
        }
    }
    @RestController static class Missing {
        @GetMapping("/items/{id}") public String item() { return "wrong"; }
    }
    @RestController static class Header {
        @GetMapping("/items") public String list(@RequestHeader String token) { return token; }
    }
    @RestController static class Multiple {
        @GetMapping({"/one","/two"}) public String show() { return "wrong"; }
    }
    @RestController static class Duplicate {
        @GetMapping(name="list", path="/other") public String other() { return "wrong"; }
    }

    @Test void plainJavaParametersAndSpringAliasesHaveOneGeneratedContract() {
        var output = compile(Assets.class);
        assertThat(output).isEqualTo(compile(Assets.class));
        var doc = JsonMapper.builder().build().readTree(output);
        var ops = doc.path("extensions").path("summer.http.endpoint@1");
        assertThat(ops.size()).isEqualTo(2);
        assertThat(ops.get(0).path("method").asString()).isEqualTo("DELETE");
        assertThat(ops.get(0).path("fields").get(0).path("source").asString()).isEqualTo("PATH");
        assertThat(ops.get(0).path("fields").get(1).path("required").asBoolean()).isFalse();
        assertThat(ops.get(1).path("path").asString()).isEqualTo("/assets/list");
        assertThat(ops.get(1).path("fields").get(0).path("source").asString()).isEqualTo("PARAM");
    }

    @Test void rejectsAmbiguousOrUnsafeMappingsBeforeTheJarIsPackaged() {
        assertThatThrownBy(() -> compile(Assets.class, Duplicate.class)).hasMessageContaining("Duplicate plugin operation");
        assertThatThrownBy(() -> compile(Missing.class)).hasMessageContaining("Missing @Field");
        assertThatThrownBy(() -> compile(Header.class)).hasMessageContaining("Unsupported plugin parameter annotation");
        assertThatThrownBy(() -> compile(Multiple.class)).hasMessageContaining("one path and verb");
        assertThatThrownBy(() -> SpringPluginPackager.generate(
                "{\"extensions\":{\"summer.http.endpoint@1\":[]}}".getBytes(StandardCharsets.UTF_8), List.of(Assets.class)))
                .hasMessageContaining("generated from Java");
    }
}
