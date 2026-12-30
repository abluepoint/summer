package com.abluepoint.summer.sample.storage;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="summer.plugin.enabled", havingValue="true")
final class PluginAttachmentCleanup {
    private final PluginFileStore files;

    PluginAttachmentCleanup(PluginFileStore files) { this.files = files; }

    @Scheduled(fixedDelayString="${summer.plugin.attachment-cleanup:PT1M}",initialDelayString="PT1M")
    void clean() { files.sweep(System.currentTimeMillis()); }
}
