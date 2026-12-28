package cn.icla.content;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Beans local to the content module: a dedicated ingest pool and a transaction template. */
@Configuration
@EnableScheduling
public class ContentConfig {
    @Bean(name = "contentTransactionTemplate")
    public TransactionTemplate contentTransactionTemplate(PlatformTransactionManager transactionManager) {
        return new TransactionTemplate(transactionManager);
    }

    @Bean(name = "ingestExecutor", destroyMethod = "shutdown")
    public ExecutorService ingestExecutor() {
        AtomicInteger seq = new AtomicInteger();
        return Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "icla-ingest-worker-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }
}
