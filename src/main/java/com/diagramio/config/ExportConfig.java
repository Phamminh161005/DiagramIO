package com.diagramio.config;

import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.domain.export.DiagramRenderer;
import com.diagramio.domain.export.ExportJobRepository;
import com.diagramio.domain.export.ExportProcessor;
import com.diagramio.domain.export.ExportService;
import com.diagramio.infrastructure.export.ExportWorker;
import com.diagramio.infrastructure.export.FormatRenderer;
import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Xuất sơ đồ (B6, ADR-0008): service phía API, phần xử lý hàng đợi, và worker khi tiến trình này chạy worker (profile
 * {@code worker}, hoặc {@code diagramio.export.worker.enabled=true} khi chạy một tiến trình cho cả hai việc).
 */
@Configuration
@EnableConfigurationProperties(ExportProperties.class)
public class ExportConfig {

    @Bean
    public DiagramRenderer diagramRenderer(ExportProperties properties) {
        return new FormatRenderer(properties.maxImageSide(), properties.maxImagePixels());
    }

    @Bean
    public ExportService exportService(DiagramRepository diagramRepository, ExportJobRepository jobs,
                                       DiagramRenderer renderer, ExportProperties properties, Clock clock) {
        return new ExportService(diagramRepository, jobs, renderer, properties.mode() == ExportProperties.Mode.ASYNC,
                properties.maxPendingPerRequester(), clock);
    }

    @Bean
    public ExportProcessor exportProcessor(ExportJobRepository jobs, DiagramRenderer renderer,
                                           ExportProperties properties, Clock clock) {
        return new ExportProcessor(jobs, renderer, properties.lease(), properties.maxAttempts(),
                properties.retention(), clock);
    }

    @Bean
    @ConditionalOnProperty("diagramio.export.worker.enabled")
    public ExportWorker exportWorker(ExportProcessor processor, DataSource dataSource, ExportProperties properties) {
        ExportProperties.Worker worker = properties.worker();
        return new ExportWorker(processor, dataSource, worker.threads(), worker.pollInterval(),
                worker.cleanupInterval());
    }
}
