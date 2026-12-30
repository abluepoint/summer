package com.abluepoint.summer.sample.catalog;

import java.util.List;

/** Read-only view of options from a published platform dictionary. */
public interface PublishedDictionaryOptions {
    String MENU_CLIENT = "menu-client";
    String WEB_CLIENT = "web";
    String WEB_BUSINESS_CLIENT = "web-business";
    static boolean isWebClient(Object code) {
        return WEB_CLIENT.equals(code) || WEB_BUSINESS_CLIENT.equals(code);
    }
    record Option(String value, String label, boolean enabled) {}
    List<Option> published(String code);
}
