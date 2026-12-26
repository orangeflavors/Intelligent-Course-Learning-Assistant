package cn.icla.qa;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * QA-owned MVC/scheduling configuration. A 180s async timeout keeps an SSE connection alive for
 * the full 60s attempt budget (plus margin) without changing the web or worker modules.
 */
@Configuration
@EnableScheduling
public class QaWebConfig implements WebMvcConfigurer {
    @Override
    public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
        configurer.setDefaultTimeout(180_000L);
    }
}
