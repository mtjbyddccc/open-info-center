package cn.infocenter.config;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalDateTimeSerializer;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/**
 * JSON 序列化配置。
 *
 * <p>时间统一输出为 {@code yyyy-MM-dd HH:mm:ss}（不带时区）——
 * 与数据库 {@code DATETIME(3)} 的存储形态、审计页的展示形态保持一致，
 * 也避免客户端解析 ISO 字符串时踩时区坑。
 *
 * <p><b>反序列化必须同样兼容该格式</b>：台账（GovMetric）等接口把实体直接当请求体，
 * 客户端把 GET 结果原样 PUT 回来是最自然的用法；默认的 ISO 解析器会拒掉
 * {@code 2026-12-01 11:17:43}（42201 请求体格式不正确）。这里同时接受
 * {@code yyyy-MM-dd HH:mm:ss} 与 ISO-8601（{@code 2026-12-01T11:17:43}）。
 */
@Configuration
public class JacksonConfig {

    /** 时间输出格式 */
    public static final String DATE_TIME_PATTERN = "yyyy-MM-dd HH:mm:ss";

    @Bean
    public Jackson2ObjectMapperBuilderCustomizer jsonCustomizer() {
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern(DATE_TIME_PATTERN);
        return builder -> builder
                .serializerByType(LocalDateTime.class, new LocalDateTimeSerializer(formatter))
                .deserializerByType(LocalDateTime.class, new LenientLocalDateTimeDeserializer(formatter));
    }

    /** 宽松解析：先按 yyyy-MM-dd HH:mm:ss，再退回 ISO-8601；空串按 null 处理 */
    static class LenientLocalDateTimeDeserializer extends JsonDeserializer<LocalDateTime> {

        private final DateTimeFormatter pattern;

        LenientLocalDateTimeDeserializer(DateTimeFormatter pattern) {
            this.pattern = pattern;
        }

        @Override
        public LocalDateTime deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
            String text = p.getText();
            if (text == null || text.isBlank()) {
                return null;
            }
            String s = text.trim();
            try {
                return LocalDateTime.parse(s, pattern);
            } catch (DateTimeParseException ignored) {
                // 客户端按 ISO 传时同样接受
                return LocalDateTime.parse(s, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            }
        }
    }
}
