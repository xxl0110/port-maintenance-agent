package com.porthub.maintenance;

import com.porthub.maintenance.config.AppProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(AppProperties.class)
public class PortMaintenanceApplication {
    public static void main(String[] args) {
        SpringApplication.run(PortMaintenanceApplication.class, args);
    }
}