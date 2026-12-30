package com.abluepoint.summer.sample.plugin;

import com.abluepoint.summer.plugin.api.PluginFileGrant;
import java.util.Objects;
import java.util.jar.JarInputStream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import static org.assertj.core.api.Assertions.*;

class PluginFileContractTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static ObjectNode read() throws Exception {
        try (var jar = new JarInputStream(Objects.requireNonNull(
                PluginFileContractTest.class.getResourceAsStream("/fixtures/plugin-data-extended.jar")))) {
            for (var entry = jar.getNextJarEntry(); entry != null; entry = jar.getNextJarEntry()) {
                if (entry.getName().equals("META-INF/summer-plugin.json"))
                    return (ObjectNode)JSON.readTree(jar.readAllBytes());
            }
        }
        throw new AssertionError("Missing extended fixture");
    }

    @Test void grantsOnlyDescribeACompleteHostControlledTransfer() throws Exception {
        var descriptor = read();
        var grants = PluginFileGrant.parse(descriptor.toString());
        assertThat(grants.values()).extracting(PluginFileGrant::action).containsExactlyInAnyOrder(PluginFileGrant.Action.values());
        var operations = (ArrayNode)descriptor.path("extensions").path(PluginFileGrant.KEY);
        var download = (ObjectNode)operations.get(3);
        download.put("repositoryId","uncontrolled");
        assertThatThrownBy(()->PluginFileGrant.parse(descriptor.toString())).isInstanceOf(IllegalArgumentException.class);
        download.remove("repositoryId");
        download.put("action","DELETE");
        assertThatThrownBy(()->PluginFileGrant.parse(descriptor.toString())).isInstanceOf(IllegalArgumentException.class);
        download.put("action","DOWNLOAD");
        download.put("detail","list");
        assertThatThrownBy(()->PluginFileGrant.parse(descriptor.toString())).isInstanceOf(IllegalArgumentException.class);
        download.put("detail","detail");
        operations.remove(0);
        assertThatThrownBy(()->PluginFileGrant.parse(descriptor.toString())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void anAttachmentIntentCannotAlsoCommitAnotherBusinessTableWrite() throws Exception {
        var descriptor = read();
        var tables = (ArrayNode)descriptor.path("extensions").path("summer.data.resource@2");
        var another = ((ObjectNode)tables.get(0)).deepCopy();
        another.put("id","unexpected");
        another.putArray("read").add("list");
        another.putArray("write").add("uploadAttachment");
        tables.add(another);
        assertThatThrownBy(()->PluginFileGrant.parse(descriptor.toString())).isInstanceOf(IllegalArgumentException.class);
    }
}
