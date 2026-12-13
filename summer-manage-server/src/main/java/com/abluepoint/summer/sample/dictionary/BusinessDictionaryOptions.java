package com.abluepoint.summer.sample.dictionary;

import com.abluepoint.summer.sample.catalog.PublishedDictionaryOptions.Option;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Fixed business vocabularies only. No draft, arbitrary code, permission or dictionary metadata access. */
@Service
public class BusinessDictionaryOptions {
    private static final Set<String> CODES = Set.of(
            "profile-gender", "business-status", "operation-result", "mail-delivery", "identity-status",
            "permission-kind", "permission-access", "runtime-provider", "runtime-status", "repository-type",
            "scope-preset", "task-status", "execution-status", "plugin-status", "session-status",
            "rotation-status", "pairing-status");
    private static final Map<String, List<String>> GROUPS = Map.of(
            "business-status", List.of("activation", "parameter", "enterprise"),
            "scope-preset", List.of("tenant-scope", "platform-scope"));
    private final DictionaryVersionRepository versions;
    private final ObjectMapper json;

    BusinessDictionaryOptions(DictionaryVersionRepository versions, ObjectMapper json) {
        this.versions = versions;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public Map<String, List<Option>> read() {
        Map<String, List<Option>> result = new LinkedHashMap<>();
        for (var row : versions.publishedOptions(CODES)) {
            var snapshot = json.readValue(row.snapshotJson(), DictionarySnapshot.class);
            if (!snapshot.publicReadable() || !snapshot.enabled()) continue;
            var groups = GROUPS.get(row.dictionaryCode());
            if (groups != null) {
                for (String group : groups) result.put(group, options(snapshot, group));
            } else {
                result.put(row.dictionaryCode(), options(snapshot, null));
            }
        }
        return result;
    }

    @Transactional(readOnly = true)
    public boolean selectableGender(String value) {
        var rows = versions.publishedOptions(Set.of("profile-gender"));
        if (rows.isEmpty()) return true; // Non-MySQL installations without the built-in vocabulary.
        var snapshot = json.readValue(rows.getFirst().snapshotJson(), DictionarySnapshot.class);
        return snapshot.enabled() && snapshot.publicReadable() && snapshot.items().stream()
                .anyMatch(item -> item.enabled() && item.value().equalsIgnoreCase(value));
    }

    static List<Option> options(DictionarySnapshot snapshot, String group) {
        Map<String, Option> items = new LinkedHashMap<>();
        snapshot.items().forEach(item -> items.put(item.value(), new Option(item.value(), item.label(), item.enabled())));
        if (group == null) return List.copyOf(items.values());
        var result = new ArrayList<Option>();
        snapshot.groups().stream().filter(g -> g.enabled() && g.code().equals(group)).findFirst()
                .ifPresent(g -> g.memberValues().forEach(value -> {
                    Option option = items.remove(value);
                    if (option != null) result.add(option);
                }));
        // Retain names for historical values, including items removed from a group.
        items.values().forEach(item -> result.add(new Option(item.value(), item.label(), false)));
        return List.copyOf(result);
    }
}
