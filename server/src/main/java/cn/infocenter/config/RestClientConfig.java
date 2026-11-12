package cn.infocenter.config;

import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;

/**
 * 出站 HTTP 客户端配置（企微接口）。
 */
@Configuration
public class RestClientConfig {

    /**
     * 企微接口客户端。
     *
     * <p>超时设置保守：企微是登录链路上的依赖，不能让客户端长时间挂住。
     */
    @Bean
    public RestTemplate restTemplate(RestTemplateBuilder builder) {
        return builder
                .setConnectTimeout(Duration.ofSeconds(5))
                .setReadTimeout(Duration.ofSeconds(10))
                .build();
    }
}
