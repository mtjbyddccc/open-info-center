package cn.infocenter.excelimport;

import cn.infocenter.mapper.TicketImportFileMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Excel 导入临时文件清理任务（V24）—— 每小时扫描 {@code ticket_import_file}：
 *
 * <ul>
 *   <li>未绑定工单（上传后放弃）且超过 TTL → 删文件 + 置 PURGED；</li>
 *   <li>已绑定工单且工单已终态（SUCCESS/FAILED/REJECTED/CANCELED）且超过 TTL →
 *       删文件 + 置 PURGED（失败工单的文件在终态超时前保留供重试）。</li>
 * </ul>
 *
 * <p>执行成功（CONSUMED）的文件本体已即时删除，登记行保留作审计溯源。
 */
@Component
public class ExcelImportFileCleaner {

    private static final Logger log = LoggerFactory.getLogger(ExcelImportFileCleaner.class);

    private final ExcelImportProperties props;
    private final TicketImportFileMapper fileMapper;

    public ExcelImportFileCleaner(ExcelImportProperties props,
                                  TicketImportFileMapper fileMapper) {
        this.props = props;
        this.fileMapper = fileMapper;
    }

    /** 每小时清理一次（fixedDelay：上一轮结束后再计时，避免任务堆积） */
    @Scheduled(fixedDelay = 3_600_000, initialDelay = 600_000)
    public void clean() {
        LocalDateTime cutoff = LocalDateTime.now().minusHours(props.getTtlHours());
        int files = 0;
        try {
            // ① 上传后一直没提单（放弃）
            for (cn.infocenter.domain.entity.TicketImportFile f
                    : fileMapper.selectUnboundExpired(cutoff)) {
                files += deleteFile(fileOf(f.getImportId()));
                fileMapper.markPurged(f.getId());
            }
            // ② 已绑定且工单终态（成功/失败/驳回/取消）超时
            for (cn.infocenter.domain.entity.TicketImportFile f
                    : fileMapper.selectBoundExpired(cutoff)) {
                files += deleteFile(fileOf(f.getImportId()));
                fileMapper.markPurged(f.getId());
            }
            if (files > 0) {
                log.info("Excel 导入临时文件清理完成：{} 个", files);
            }
        } catch (Exception e) {
            log.warn("Excel 导入临时文件清理失败：{}", e.getMessage());
        }
    }

    /** 删文件（不存在视为已清理，幂等） */
    private int deleteFile(Path p) {
        try {
            return Files.deleteIfExists(p) ? 1 : 0;
        } catch (Exception e) {
            log.warn("临时文件删除失败：{}，原因={}", p, e.getMessage());
            return 0;
        }
    }

    /** 磁盘路径：dir/{importId}.xlsx（与 ExcelImportService.fileOf 同口径） */
    private Path fileOf(String importId) {
        String dir = props.getDir() == null || props.getDir().isBlank()
                ? System.getProperty("java.io.tmpdir") + java.io.File.separator + "infocenter-import"
                : props.getDir();
        return Path.of(dir, importId + ".xlsx");
    }
}
