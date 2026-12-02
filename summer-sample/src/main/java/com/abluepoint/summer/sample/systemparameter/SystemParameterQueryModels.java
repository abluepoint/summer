package com.abluepoint.summer.sample.systemparameter;

import java.util.List;

record SystemParameterQueryPage(
        List<?> items,
        int page,
        int size,
        long totalElements,
        int totalPages,
        String projection
) {
}

record SystemParameterQueryCount(long totalElements) {
}

record SystemParameterSummaryView(
        String id,
        String key,
        SystemParameterType type,
        SystemParameterStatus status,
        String description
) {
}

record SystemParameterDetailRow(
        String id,
        String parameterKey,
        String valueType,
        String valueJson,
        String valuePattern,
        String description,
        String status,
        Long version,
        String tenantId,
        Object createdAt,
        Object updatedAt
) {
}

record SystemParameterSummaryRow(
        String id,
        String parameterKey,
        String valueType,
        String status,
        String description
) {
}
