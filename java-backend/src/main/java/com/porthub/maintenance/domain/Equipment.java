package com.porthub.maintenance.domain;

public record Equipment(
        long id,
        String sourceId,
        String name,
        String code,
        String typeRaw,
        String typeNorm,
        String manufacturer,
        String commissionedDate,
        String status
) {
}