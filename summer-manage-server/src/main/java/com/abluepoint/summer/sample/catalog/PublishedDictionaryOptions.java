package com.abluepoint.summer.sample.catalog;

import java.util.List;

/** Read-only view of options from a published platform dictionary. */
public interface PublishedDictionaryOptions {
    String MENU_CLIENT = "menu-client";
    String WEB_CLIENT = "web";
    record Option(String value, String label, boolean enabled) {}
    List<Option> published(String code);
}
