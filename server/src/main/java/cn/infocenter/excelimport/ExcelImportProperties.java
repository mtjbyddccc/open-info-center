package cn.infocenter.excelimport;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Excel 导入配置（{@code infocenter.excel-import.*}，V24）。
 *
 * <p>全部有默认值，部署环境零配置即可用；k8s 下建议把 {@code dir} 指到
 * hostPath 持久卷（与 app-log-volume 同模式），避免容器重建丢临时文件。
 */
@Data
@ConfigurationProperties(prefix = "infocenter.excel-import")
public class ExcelImportProperties {

    /** 临时文件目录（importId.xlsx 落盘处）；空 = {java.io.tmpdir}/infocenter-import */
    private String dir;

    /** 单文件大小上限（字节），默认 20MB */
    private long maxFileSize = 20L * 1024 * 1024;

    /** 数据行数上限，默认 50 万 */
    private long maxRows = 500_000;

    /** 列数上限，默认 200 */
    private int maxColumns = 200;

    /** 类型推断采样行数，默认 100 */
    private int sampleRows = 100;

    /** 分批写入批大小，默认 500 */
    private int batchSize = 500;

    /** 临时文件保留时长（小时）：终态/未绑定超过该时长即清理，默认 24h */
    private int ttlHours = 24;

    /** 执行线程池大小（全局并发导入数），默认 2 */
    private int executorThreads = 2;

    /** 单次导入整体超时（分钟），超时按失败收尾并 DROP 建出的表，默认 120 分钟 */
    private int executeTimeoutMinutes = 120;
}
