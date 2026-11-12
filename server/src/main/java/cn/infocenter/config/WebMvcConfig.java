package cn.infocenter.config;

import cn.infocenter.mapper.SysUserMapper;
import cn.infocenter.security.JwtAuthFilter;
import cn.infocenter.security.JwtService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

/**
 * Web 层配置：注册认证过滤器与 CORS 策略。
 *
 * <p>本项目不用 Spring Security，认证由 {@link JwtAuthFilter} 承担，
 * 通过 {@link FilterRegistrationBean} 显式注册（而不是把 Filter 声明成 Bean），
 * 这样能明确指定执行顺序与作用范围。
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final InfocenterProperties infocenterProps;

    public WebMvcConfig(InfocenterProperties infocenterProps) {
        this.infocenterProps = infocenterProps;
    }

    /**
     * 认证过滤器：早于 DispatcherServlet 执行，作用范围覆盖全部接口。
     * 公开接口在过滤器内部按路径放行（见 {@link JwtAuthFilter#isPublic}）。
     */
    @Bean
    public FilterRegistrationBean<JwtAuthFilter> jwtAuthFilter(
            JwtService jwtService,
            SysUserMapper sysUserMapper,
            JwtProperties jwtProps,
            InfocenterProperties props,
            ObjectMapper objectMapper) {
        FilterRegistrationBean<JwtAuthFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new JwtAuthFilter(jwtService, sysUserMapper, jwtProps, props, objectMapper));
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        registration.setName("jwtAuthFilter");
        return registration;
    }

    /**
     * CORS。
     *
     * <p>Electron 客户端若从渲染进程直接请求服务端（origin 为 {@code file://} 或 {@code null}），
     * 浏览器会先发预检请求，服务端不响应 CORS 头就会被拦。
     * 因此通过 {@code infocenter.cors-allowed-origins} 显式放行 —— <b>默认不启用</b>，
     * 生产环境应只填客户端实际使用的来源。
     */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        List<String> origins = infocenterProps.getCorsAllowedOrigins();
        if (origins == null || origins.isEmpty()) {
            return;
        }
        registry.addMapping("/api/**")
                .allowedOrigins(origins.toArray(String[]::new))
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .exposedHeaders("X-Client-Version")
                .allowCredentials(true)
                .maxAge(3600);
    }
}
