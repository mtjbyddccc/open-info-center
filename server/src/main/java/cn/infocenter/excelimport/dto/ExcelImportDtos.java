package cn.infocenter.excelimport.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Excel 导入域 DTO（契约见 `server/api/07-excel-import.md`）。
 *
 * <p><b>红线</b>：请求不收列类型 / DDL 结论 —— 类型推断与 DDL 生成全部由服务端完成；
 * 提单时还会重读临时文件重做推断（不信任解析预览接口的缓存结论）。
 */
public final class ExcelImportDtos {

    private ExcelImportDtos() {
    }

    // ==================================================================
    // 上传解析（parse）
    // ==================================================================

    /** 单列推断结果（对外响应） */
    public record ImportColumnView(
            String name,
            String rawHeader,
            String dbType,
            boolean nullable) {
    }

    /** 导入列元数据（payload 与内部传递用） */
    public record ImportColumn(
            String name,
            String header,
            String type,
            boolean nullable) {
    }

    /**
     * 上传解析结果。
     *
     * @param importId           后续提单凭据（UUID）
     * @param fileName/fileSize  原始文件信息
     * @param sheetNames         全部 sheet 名（供切换）
     * @param selectedSheet      本次解析的 sheet
     * @param totalRows          数据行数（不含表头）
     * @param columns            列元数据
     * @param previewRows        前 20 行预览（值统一转字符串）
     * @param ddl                生成的 CREATE TABLE（MySQL 口径预览）
     * @param tableName          默认目标表名（由文件名 sanitize）
     * @param suggestedTableName 表名冲突时的建议名
     * @param warnings           列名重命名 / 类型收窄 / 空表头等提示
     */
    public record ParseResult(
            String importId,
            String fileName,
            Long fileSize,
            List<String> sheetNames,
            String selectedSheet,
            long totalRows,
            List<ImportColumnView> columns,
            List<List<String>> previewRows,
            String ddl,
            String tableName,
            String suggestedTableName,
            List<String> warnings) {
    }

    // ==================================================================
    // 提单
    // ==================================================================

    /**
     * Excel 导入提单请求。
     *
     * @param tableName 目标表名（缺省用解析时的 suggestedTableName / 文件名派生）
     * @param auditorUserIds 审批人（免审批库可空）
     */
    public record SubmitImportRequest(
            @NotNull(message = "importId 不能为空") String importId,
            @NotNull(message = "数据源不能为空") Long dsId,
            String tableName,
            @NotBlank(message = "标题不能为空") @Size(max = 255, message = "标题不能超过 255 字") String title,
            @NotBlank(message = "导入原因不能为空") @Size(max = 1024, message = "导入原因不能超过 1024 字") String reason,
            List<Long> auditorUserIds) {
    }

    // ==================================================================
    // 进度查询
    // ==================================================================

    /**
     * 导入执行进度。
     *
     * @param phase PENDING/CREATING_TABLE/INSERTING/SUCCESS/FAILED/INTERRUPTED
     * @param percent 服务端算好（0~100），前端直接渲染
     */
    public record ImportProgressView(
            String ticketNo,
            String status,
            String phase,
            long totalRows,
            long importedRows,
            long failedRows,
            int percent,
            Integer speedRowsPerSec,
            String errorMsg,
            String startedAt,
            String finishedAt) {
    }
}
