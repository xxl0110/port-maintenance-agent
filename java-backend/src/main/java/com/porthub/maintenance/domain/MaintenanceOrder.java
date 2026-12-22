package com.porthub.maintenance.domain;

import java.time.LocalDateTime;

public record MaintenanceOrder(
        long id,
        LocalDateTime startTime,
        String deviceName,
        String projectName,
        String ownerName,
        String ownerNo,
        String partName,
        String content,
        String repairLevel,
        String maintenanceLevel,
        String flow,
        String major
) {
}