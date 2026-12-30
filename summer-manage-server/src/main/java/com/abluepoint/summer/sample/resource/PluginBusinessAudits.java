package com.abluepoint.summer.sample.resource;

/** Delivery is post-commit. Unacknowledged receipts remain in the application database. */
public interface PluginBusinessAudits {
    void afterCommit(PluginPublications.Entry entry);
}
