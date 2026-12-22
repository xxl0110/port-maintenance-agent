package com.porthub.maintenance.domain;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record SparePart(
        long id,
        String materialCode,
        String materialName,
        String categoryName,
        String unitRaw,
        String unitNorm,
        BigDecimal internalPrice,
        BigDecimal outboundQty,
        LocalDateTime bizTime
) {
}