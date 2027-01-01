package com.abluepoint.summer.sample.task;

import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.api.PluginTaskDefinition;
import com.abluepoint.summer.plugin.spi.PluginTask;
import com.abluepoint.summer.sample.resource.PluginPublications;
import java.util.*;
import java.util.function.IntConsumer;
import org.springframework.stereotype.Component;

@Component
final class TrustedTaskRegistry {
    private final Map<String, RegisteredTaskHandler> handlers;
    private final PluginPublications plugins;

    TrustedTaskRegistry(List<RegisteredTaskHandler> registered, PluginPublications plugins) {
        this.plugins = plugins;
        var values = new TreeMap<String, RegisteredTaskHandler>();
        for (RegisteredTaskHandler handler : registered) {
            String type = handler.taskType();
            if (type == null || !type.matches("[A-Za-z][A-Za-z0-9_.-]{0,79}"))
                throw new IllegalArgumentException("Invalid registered task type");
            if (values.putIfAbsent(type, handler) != null)
                throw new IllegalArgumentException("Duplicate registered task type");
        }
        handlers = Collections.unmodifiableMap(values);
    }

    record Binding(TrustedTaskTypeView view, PluginPublications.Entry source, PluginTaskDefinition definition,
                   boolean available) {}

    // The installation UUID survives disable/enable, but changes on every reinstall.
    Map<String, Binding> catalog() {
        var result = new LinkedHashMap<String, Binding>();
        for (String type : handlers.keySet()) {
            var view = new TrustedTaskTypeView(type, type, "", null, null, null, List.of());
            result.put(type, new Binding(view, null, null, true));
        }
        for (var entry : plugins.entries()) {
            var tasks = entry.snapshot().tasks();
            if (tasks.isEmpty()) continue;
            boolean ready = plugins.ready(entry);
            for (var task : tasks) {
                String key = "p:" + entry.installId() + ":" + task.id();
                var view = new TrustedTaskTypeView(key, task.name(), task.description(), entry.id(),
                        entry.snapshot().displayName(), entry.version(), task.parameters());
                if (result.putIfAbsent(key, new Binding(view, entry, task, ready)) != null)
                    throw new IllegalStateException("Duplicate task binding");
            }
        }
        return result;
    }

    List<TrustedTaskTypeView> types() {
        return catalog().values().stream().filter(Binding::available).map(Binding::view).toList();
    }

    boolean supports(String type) {
        return type != null && (handlers.containsKey(type) || (type.startsWith("p:") && available(catalog().get(type))));
    }

    static boolean available(Binding binding) { return binding != null && binding.available(); }

    private Binding require(String type) {
        Binding binding = catalog().get(type);
        if (!available(binding))
            throw SummerException.withMessage(TaskReturnCode.TYPE_UNTRUSTED, "Task type is not trusted: " + type);
        return binding;
    }

    Map<String, Object> normalize(String type, Map<String, Object> input) {
        var definition = require(type).definition();
        if (definition == null) return input == null ? Map.of() : input;
        try { return definition.normalize(input); }
        catch (IllegalArgumentException invalid) {
            throw SummerException.withMessage(TaskReturnCode.INVALID, invalid.getMessage());
        }
    }

    void execute(String type, Map<String, Object> parameters, IntConsumer progress) {
        var handler = handlers.get(type);
        if (handler != null) {
            handler.execute(Map.copyOf(parameters), progress);
            return;
        }
        var binding = require(type);
        var values = new LinkedHashMap<>(parameters);
        var context = new PluginTask.Context((String) values.remove("_summerTaskId"), binding.definition().id(),
                (String) values.remove("_summerTaskIdempotencyKey"), values, progress);
        plugins.current(binding.source()).executeTask(binding.source().revision(), context);
    }
}
