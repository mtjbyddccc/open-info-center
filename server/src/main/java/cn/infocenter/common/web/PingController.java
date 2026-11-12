package cn.infocenter.common.web;

import cn.infocenter.common.api.ApiResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 健康检查（免鉴权）。
 */
@RestController
@RequestMapping("/api/v1")
public class PingController {

    @GetMapping("/ping")
    public ApiResponse<Map<String, Object>> ping() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", "UP");
        // 直接交 LocalDateTime 给 Jackson，格式由 JacksonConfig 统一为 yyyy-MM-dd HH:mm:ss
        data.put("serverTime", LocalDateTime.now());
        return ApiResponse.ok(data);
    }
}
