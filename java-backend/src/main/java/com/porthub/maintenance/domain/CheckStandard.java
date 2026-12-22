package com.porthub.maintenance.domain;

public record CheckStandard(
        long id,
        int seq,
        String equipmentType,
        String equipmentName,
        String inspectPart,
        String inspectItem,
        String standardText,
        String inspectMajor,
        String cycleValue,
        String cycleUnit
) {
}