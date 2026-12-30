package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.plugin.spi.PublishedConfiguration;
import com.abluepoint.summer.sample.resource.PluginConfigurationGate;
import com.abluepoint.summer.sample.dictionary.PublishedDictionaryReader;
import com.abluepoint.summer.sample.resource.PluginConfigurationSource;
import com.abluepoint.summer.sample.systemparameter.PublishedParameterReader;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/** No parameter is exportable solely because a bundle asks for it. New keys require host review. */
@Component
final class PublishedPluginConfiguration implements PluginConfigurationSource {
    private record Bounds(int minimum, int maximum) {}
    private static final Map<String, Bounds> NON_SENSITIVE_INTEGERS = Map.of(
            "asset.name.max-length", new Bounds(1, 120));
    private final PublishedDictionaryReader dictionaries;
    private final PublishedParameterReader parameters;

    private final PluginConfigurationGate gate;

    PublishedPluginConfiguration(PublishedDictionaryReader dictionaries, PublishedParameterReader parameters,
                                 PluginConfigurationGate gate) {
        this.gate = gate;
        this.dictionaries = dictionaries;
        this.parameters = parameters;
    }

    @Override public PublishedConfiguration forCaller(String tenantId, Authentication actor) {
        return new PublishedConfiguration() {
            @Override public List<Option> dictionary(String code) {
                var items = gate.read(tenantId, actor, PluginConfigurationGate.Source.DICTIONARY,
                        () -> dictionaries.forPlugin(code,actor));
                return items.stream().map(item -> new Option((String) item.get("value"), (String) item.get("label"),
                        ((Number) item.get("sortOrder")).intValue())).toList();
            }

            @Override public int integer(String key) {
                var bounds = NON_SENSITIVE_INTEGERS.get(key);
                if (bounds == null) throw denied();
                Object value = gate.read(tenantId, actor, PluginConfigurationGate.Source.PARAMETER,
                        () -> parameters.readInteger(key, actor).orElseThrow(PublishedPluginConfiguration::denied).value());
                if (!(value instanceof Number number)) throw denied();
                try {
                    int result = new java.math.BigDecimal(number.toString()).intValueExact();
                    if (result < bounds.minimum || result > bounds.maximum) throw denied();
                    return result;
                } catch (NumberFormatException | ArithmeticException invalid) {
                    throw denied();
                }
            }
        };
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Published plugin parameter unavailable");
    }
}
