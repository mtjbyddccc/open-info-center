package cn.infocenter.config;

import com.fasterxml.jackson.datatype.jsr310.ser.LocalDateTimeSerializer;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * JSON 序列化配置。
 *
 * <p>时间统一输出为 {@code yyyy-MM-dd HH:mm:ss}（不带时区）——
 * 与数据库 {@code DATETIME(3)} 的存储形态、审计页的展示形态保持一致，
 * 也避免客户端解析 ISO 字符串时踩时区坑。
 */
@Configuration
public class JacksonConfig {

    /** 时间输出格式 */
    public static final String DATE_TIME_PATTERN = "yyyy-MM-dd HH:mm:ss";

    @Bean
    public Jackson2ObjectMapperBuilderCustomizer jsonCustomizer() {
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern(DATE_TIME_PATTERN);
        return builder -> builder.serializerByType(LocalDateTime.class, new LocalDateTimeSerializer(formatter));
    }
}
