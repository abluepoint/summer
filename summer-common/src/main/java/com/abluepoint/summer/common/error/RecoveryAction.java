package com.abluepoint.summer.common.error;

/** Client guidance only. No action authorizes automatic replay of a write. */
public enum RecoveryAction {
    NONE, CORRECT_INPUT, RELOGIN, CONTACT_ADMIN, REFRESH, RETRY_LATER;

    @com.fasterxml.jackson.annotation.JsonCreator
    public static RecoveryAction fromWire(String action) {
        for (var known : values()) if (known.name().equals(action)) return known;
        return NONE;
    }
}
