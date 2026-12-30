package com.abluepoint.summer.plugin.api;

import com.abluepoint.summer.common.error.CommonReturnCode;
import com.abluepoint.summer.common.error.SummerException;
import com.abluepoint.summer.plugin.spi.PluginAccess;

import java.util.*;

/** Host-side access for trusted adapters. This package is not exported to plugin bundles. */
public interface PluginInvocation extends PluginAccess {
    record Command(String installId, String actor, String version, long revision, String key) {
        public Command {
            if (installId == null || installId.isBlank() || installId.length() > 64 || actor == null
                    || actor.isBlank() || actor.length() > 128 || version == null || version.isBlank()
                    || version.length() > 40 || revision < 1 || key == null || key.isBlank() || key.length() > 128)
                throw new SummerException(CommonReturnCode.INVALID_ARGUMENT);
        }
        @Override public String toString() { return "Plugin command (redacted)"; }
    }

    default Command command() { throw new SummerException(CommonReturnCode.IDEMPOTENCY_REQUIRED); }

    record Records(long revision, boolean all, boolean self, String subject, Set<String> departments,
                   String currentDepartment) {
        public Records {
            departments = Collections.unmodifiableSet(new TreeSet<>(departments));
            if (revision < 0 || subject == null || subject.isBlank() || subject.length() > 128
                    || departments.stream().anyMatch(id -> id.isBlank() || id.length() > 64)
                    || currentDepartment != null && (currentDepartment.isBlank() || currentDepartment.length() > 64))
                throw new SummerException(CommonReturnCode.FORBIDDEN);
        }
        public boolean empty() { return !all && !self && departments.isEmpty(); }
        public boolean canCreate() {
            return currentDepartment != null && (all || self || departments.contains(currentDepartment));
        }
    }

    @FunctionalInterface
    interface RecordPolicy {
        Records records(String resource, String action);
    }

    Records records(String resource, String action);
}
