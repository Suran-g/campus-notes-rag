/**
 * 文件作用：RAG 模块的配置类，开启异步执行并注册索引专用的线程池与配置属性 Bean。
 * 所属层次：配置层（@Configuration/@ConfigurationProperties）
 * 代码逻辑：
 * 1. @EnableAsync 使 @Async 生效，@EnableConfigurationProperties(EmbeddingProperties.class) 把 embedding.* 配置注册为可注入 Bean。
 * 2. indexExecutor：核心 2、最大 4、队列 1000、线程名前缀 note-index-，承载单篇笔记的常规索引任务。队列从 100 放大到 1000 的原因：
 *    每个任务都要调用本地 embedding 服务，单篇耗时可达数秒，突发保存（批量导入、快速连点）时 100 的容量很容易被占满；
 *    放大后可吸收约一千篇的突发，而拒绝策略仍保持默认的 AbortPolicy，队列满时由 NoteIndexListener 显式把笔记标记为 FAILED，不会静默丢弃。
 * 3. reindexExecutor：核心与最大均为 1、队列 1000、线程名前缀 note-reindex-，用单线程串行化全量重建，防止多用户同时重建打爆向量服务。
 * 4. 两个 Bean 都显式 initialize() 后返回；NoteIndexListener 注入 indexExecutor 手动提交任务，不再依赖 @Async 按名称选用。
 */
package com.campus.notes.rag;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
@EnableAsync
@EnableConfigurationProperties(EmbeddingProperties.class)
public class RagConfig {

    @Bean(name = "indexExecutor")
    ThreadPoolTaskExecutor indexExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(1000);
        executor.setThreadNamePrefix("note-index-");
        executor.initialize();
        return executor;
    }

    @Bean(name = "reindexExecutor")
    ThreadPoolTaskExecutor reindexExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(1000);
        executor.setThreadNamePrefix("note-reindex-");
        executor.initialize();
        return executor;
    }
}
