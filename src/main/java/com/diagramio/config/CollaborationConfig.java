package com.diagramio.config;

import com.diagramio.domain.TransactionRunner;
import com.diagramio.domain.collab.CollaborationService;
import com.diagramio.domain.collab.DiagramOperationLog;
import com.diagramio.domain.diagram.DiagramRepository;
import com.diagramio.infrastructure.collab.DiagramEventBus;
import com.diagramio.infrastructure.collab.RedisDiagramEventChannel;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;

/**
 * Cộng tác theo thao tác (B8, ADR-0010): domain service và bus sự kiện. Sự kiện đi giữa các instance qua Redis khi chế
 * độ cache có Redis (cũng là khi có nhiều instance, AGENTS.md), chỉ trong JVM khi không. Phần WebSocket ở
 * {@link WebSocketConfig} (chỉ khi có web server).
 */
@Configuration
@EnableConfigurationProperties(CollaborationProperties.class)
public class CollaborationConfig {

    @Bean
    public DiagramEventBus diagramEventBus(CollaborationProperties properties, CacheProperties cache,
                                           ObjectProvider<RedisConnectionFactory> redis, ObjectMapper objectMapper,
                                           MeterRegistry registry) {
        RedisDiagramEventChannel remote = cache.mode().usesRedis()
                ? new RedisDiagramEventChannel(redis.getObject(), objectMapper, properties.subscribeRetry(), registry)
                : null;
        return new DiagramEventBus(remote, properties.eventQueue(), properties.reorderWait(), registry);
    }

    @Bean
    public CollaborationService collaborationService(DiagramRepository diagramRepository,
                                                     DiagramOperationLog operationLog,
                                                     TransactionRunner transactionRunner,
                                                     DiagramEventBus events, Clock clock,
                                                     CollaborationProperties properties) {
        return new CollaborationService(diagramRepository, operationLog, transactionRunner, events, clock,
                properties.keptBatches());
    }
}
