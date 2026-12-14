package com.abluepoint.summer.common.error;

/** Client guidance only. No action authorizes automatic replay of a write. */
public enum RecoveryAction {
    NONE, CORRECT_INPUT, RELOGIN, CONTACT_ADMIN, REFRESH, RETRY_LATER
}
