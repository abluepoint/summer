package com.abluepoint.summer.sample.task;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.api.PluginRuntime;
import com.abluepoint.summer.plugin.api.PluginSnapshot;
import com.abluepoint.summer.plugin.api.PluginTaskDefinition;
import com.abluepoint.summer.plugin.spi.PluginTask;
import com.abluepoint.summer.sample.resource.PluginPublications;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PluginTaskBindingTest {
    private static final String DECLARATION = """
            {"domain":"PLATFORM","backend":"spring-mvc","components":["example.Check"],
             "extensions":{"summer.task.handler@1":[{"id":"check","name":"Check","handler":"example.Check",
              "parameters":[{"key":"name","label":"Name","type":"TEXT","required":true,"maxLength":4},
               {"key":"mode","label":"Mode","type":"SELECT","options":[{"value":"a","label":"A"}]},
               {"key":"count","label":"Count","type":"INTEGER","min":0,"max":9,"defaultValue":0},
               {"key":"flag","label":"Flag","type":"BOOLEAN","required":true,"defaultValue":false}]}]}}
            """;

    @Test void tenantPluginsCannotRegisterPlatformJobs() {
        assertThrows(IllegalArgumentException.class, () ->
                PluginTaskDefinition.parse(DECLARATION.replace("PLATFORM", "TENANT")));
    }

    @Test void validatesCalendarDatesAtSaveTime() {
        var date = PluginTaskDefinition.parse(DECLARATION.replace("\"TEXT\"","\"DATE\"").replace(",\"maxLength\":4","")).getFirst();
        assertEquals("2028-02-29", date.normalize(Map.of("name","2028-02-29")).get("name"));
        for (var bad : List.of("2027-02-29","2000-13-01","2024-1-1","0000-01-01"))
            assertThrows(IllegalArgumentException.class, () -> date.normalize(Map.of("name",bad)));
    }

    @Test void validatesSchemaAndTypedDefaults() {
        var type = PluginTaskDefinition.parse(DECLARATION).getFirst();
        assertEquals(Map.of("name","ok","flag",false,"count",0), type.normalize(Map.of("name","ok")));
        for (var args : List.<Map<String,Object>>of(Map.of(), Map.of("name"," "), Map.of("name","12345"),
                Map.of("name","ok","count","2"), Map.of("name","ok","count",1.5), Map.of("name","ok","count",10),
                Map.of("name","ok","mode","b"), Map.of("name","ok","flag","true"),
                Map.of("name","ok","_summerTaskId","spoof"), Collections.singletonMap("name",null)))
            assertThrows(IllegalArgumentException.class, () -> type.normalize(args));
        for (String bad : List.of("tenantId","name","__proto__","a.b","constructor"))
            assertThrows(IllegalArgumentException.class, () -> PluginTaskDefinition.parse(DECLARATION.replace("flag",bad)));
        for (String change : List.of("\"min\":10", "\"maxLength\":5", "\"min\":1", "\"min\":null"))
            assertThrows(IllegalArgumentException.class, () -> PluginTaskDefinition.parse(DECLARATION.replace("\"min\":0",change)));
    }

    private PluginPublications.Entry entry(String installation) {
        var snapshot = new PluginSnapshot("example","Example","PLATFORM",DECLARATION,Set.of(),Map.of(),Map.of());
        return new PluginPublications.Entry(new PluginRuntime.Revision("example","digest",1),installation,
                "publisher","1.0.0",true,snapshot,Map.of(),Map.of());
    }

    @Test void dispatchesWithHostContextAndNeverTransfersBindingsToReinstall() {
        var plugins = mock(PluginPublications.class);
        var runtime = mock(PluginRuntime.class);
        var registry = new TrustedTaskRegistry(List.of(), plugins);
        var first = entry("one");
        when(plugins.entries()).thenReturn(List.of(first));
        assertTrue(registry.types().isEmpty());
        when(plugins.ready(first)).thenReturn(true);
        when(plugins.current(first)).thenReturn(runtime);
        var key = registry.types().getFirst().taskType();
        var args = new HashMap<>(registry.normalize(key,Map.of("name","ok")));
        args.put("_summerTaskId","task");
        args.put("_summerTaskIdempotencyKey","receipt");
        registry.execute(key,args, percent -> {});
        var context = ArgumentCaptor.forClass(PluginTask.Context.class);
        verify(runtime).executeTask(eq(first.revision()),context.capture());
        assertEquals("receipt",context.getValue().idempotencyKey());
        assertEquals("task",context.getValue().taskId());
        assertEquals(Map.of("name","ok","count",0,"flag",false),context.getValue().parameters());
        when(plugins.ready(first)).thenReturn(false);
        assertThrows(SummerException.class, () -> registry.execute(key,args, percent -> {}));
        var next = entry("two");
        when(plugins.entries()).thenReturn(List.of(next));
        when(plugins.ready(next)).thenReturn(true);
        assertFalse(registry.supports(key));
        assertNotEquals(key,registry.types().getFirst().taskType());
        assertThrows(SummerException.class, () -> registry.normalize(key, Map.of("name","ok")));
        verifyNoMoreInteractions(runtime);
    }
}
