package cn.infocenter.config;

import lombok.Data;
import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
     * 最新安装包下载地址（如内网 nginx / 文件服务器上的 {@code InfoCenter-Setup-x.y.z.exe}）。
     *
     * <p>随 {@code 40304} 一起下发，客户端「强制升级」弹窗的「下载最新安装包」按钮直接用它。
     * 留空时客户端只能提示「请联系管理员获取安装包」—— 开启强制升级前必须配好，
     * 否则用户被拦下来却无处可下。
     */
    private String clientDownloadUrl = "";

    /** 新版本说明（可选，一句话即可，展示在升级弹窗里） */
    private String clientReleaseNote = "";

    /**
     * 构造版本强控（{@code 40304}）随响应下发的结构化数据。
     *
     * <p>登录接口与 JWT 过滤器两处都会抛这个错误，抽出来保证两边字段完全一致 ——
     * 客户端只需按一套字段解析。
     *
     * @param currentVersion 客户端上报的版本（可能为 {@code null}）
     */
    public Map<String, Object> versionPolicyData(String currentVersion) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("currentVersion", currentVersion == null ? "未知" : currentVersion);
        data.put("minVersion", minClientVersion);
        if (clientDownloadUrl != null && !clientDownloadUrl.isBlank()) {
            data.put("downloadUrl", clientDownloadUrl.trim());
        }
        if (clientReleaseNote != null && !clientReleaseNote.isBlank()) {
            data.put("releaseNote", clientReleaseNote.trim());
        }
        return data;
    }

    /**
     * 允许跨域访问的来源列表（{@code infocenter.cors-allowed-origins}）。
     *
     * <p><b>默认不启用</b>。Electron 渲染进程直接请求服务端时 origin 为
     * {@code file://} / {@code null}，需显式放行；生产环境应只填客户端实际使用的来源。
     */
    private List<String> corsAllowedOrigins = List.of();

    /**
     * D14 语句放行名单<b>平台级总开关</b>（{@code infocenter.ticket.stmt-whitelist-enabled}）。
     *
     * <p><b>默认关闭（false）</b>：所有拦截语句（变更）一律走审批，不做「相似模板免审」。
     * 开关关闭时判定链路直接跳过放行名单查询 —— 历史已产生的放行资格是「算」出来的
     * （按已通过工单实时查表），不是存出来的，因此无需清理数据，关掉即刻全部失效。
     *
     * <p>将来要启用该机制，把配置改为 {@code true} 即可（还需配合各数据源的
     * {@code ds_datasource.is_stmt_whitelist_enabled} 库级开关）。
     */
    private boolean ticketStmtWhitelistEnabled = false;

    /**
     * OpenMetadata 同步配置（{@code infocenter.om.*}，需求 11 · 口径审计）。
     *
     * <p>指标口径台账（{@code gov_metric}）增删改经审核通过后，
     * 由 {@code OmMetricPushService} 异步推送 OM Metric 实体。
     * host/token 走环境变量注入，仓库内不落明文 token。
     */
    private final Om om = new Om();

    @Data
    public static class Om {
        /**
         * OM 服务地址（如 {@code https://openmetadata.nbhooya.net}）。
         * <b>空 = 同步功能整体禁用</b>：推送静默跳过，{@code synced_to_om} 恒「未同步」，
         * 台账功能完全不受影响。
         */
        @Getter
        private String host = "";

        /** OM Bot JWT（OpenMetadata 机器人令牌，isBot=true 的 long-lived token）。 */
        @Getter
        private String token = "";

        /**
         * 推送二级开关（默认 false）。host/token 配好后仍需显式打开才真正推送——
         * 避免部署环境刚配上地址就自动开始推送，便于先验证连通再放开。
         */
        @Getter
        private boolean pushEnabled = false;
    }
}
