package com.porthub.maintenance.domain;

import java.math.BigDecimal;

public record FaultStat(
        long id,
        String month,
        String equipmentType,
        String faultLevel,
        Integer faultCount,
        BigDecimal faultHours
) {
}