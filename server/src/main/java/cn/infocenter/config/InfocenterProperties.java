package cn.infocenter.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * 平台级配置（{@code infocenter.*} 根级）。
 */
@Data
@ConfigurationProperties(prefix = "infocenter")
public class InfocenterProperties {

    /**
     * 客户端最低版本（语义化版本，如 {@code 1.0.0}）。
     * 低于该版本的客户端在登录时会被拒绝；已登录的低版本客户端
     * 在后续请求中也会被拦下（版本强控）。
     */
    private String minClientVersion = "1.0.0";

    /**
     * 允许跨域访问的来源列表（{@code infocenter.cors-allowed-origins}）。
     *
     * <p><b>默认不启用</b>。Electron 渲染进程直接请求服务端时 origin 为
     * {@code file://} / {@code null}，需显式放行；生产环境应只填客户端实际使用的来源。
     */
    private List<String> corsAllowedOrigins = List.of();
}
