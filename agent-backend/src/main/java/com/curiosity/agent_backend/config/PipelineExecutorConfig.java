package com.curiosity.agent_backend.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

@Configuration
class PipelineExecutorConfig {

    // Tek iş parçacığı: aynı anda tek adım (GPU/XTTS paylaşılmaz), diğer projeler sırada bekler
    @Bean(name = "pipelineExecutor")
    Executor pipelineExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setThreadNamePrefix("pipeline-");
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.initialize();
        return executor;
    }
}
