package cn.infocenter.excelimport;

import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.entity.TicketImportFile;
import cn.infocenter.domain.enums.DbType;
import cn.infocenter.excelimport.dto.ExcelImportDtos.ImportColumnView;
import cn.infocenter.excelimport.dto.ExcelImportDtos.ParseResult;
import cn.infocenter.mapper.TicketImportFileMapper;
import cn.infocenter.query.QueryExecutor;
import cn.infocenter.security.LoginUser;
import com.alibaba.excel.EasyExcel;
import com.alibaba.excel.ExcelReader;
import com.alibaba.excel.context.AnalysisContext;
import com.alibaba.excel.read.metadata.ReadSheet;
import com.alibaba.excel.read.listener.ReadListener;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Excel 上传解析服务（V24）—— 校验 → 落盘 → 流式解析推断 → DDL 预览 → 表名冲突检测。
 *
 * <p><b>红线</b>：
 * <ul>
 *   <li>磁盘文件名 = 服务端生成的 UUID（{@code dir/{importId}.xlsx}），路径永不来自客户端；</li>
 *   <li>固定首行为表头；类型推断 / DDL 生成全部由服务端完成；</li>
 *   <li>提单时 {@link #reparse} 会重读临时文件重做推断 —— 不信任解析预览的缓存结论
 *       （红线「服务端重做解析」，预览与提交之间文件可能已被替换）。</li>
 * </ul>
 */
@Service
public class ExcelImportService {

    private static final Logger log = LoggerFactory.getLogger(ExcelImportService.class);

    /** 预览行数 */
    private static final int PREVIEW_ROWS = 20;

    /** xlsx 魔数（zip 头），防改扩展名绕过 */
    private static final byte[] XLSX_MAGIC = {'P', 'K', 0x03, 0x04};

    private final ExcelImportProperties props;
    private final TicketImportFileMapper fileMapper;
    private final QueryExecutor queryExecutor;
    private final ObjectMapper objectMapper;

    public ExcelImportService(ExcelImportProperties props,
                              TicketImportFileMapper fileMapper,
                              QueryExecutor queryExecutor,
                              ObjectMapper objectMapper) {
        this.props = props;
        this.fileMapper = fileMapper;
        this.queryExecutor = queryExecutor;
        this.objectMapper = objectMapper;
    }

    // ==================================================================
    // 上传 + 解析预览
    // ==================================================================

    /**
     * 上传 + 解析预览。
     *
     * <p>动作顺序：扩展名/大小/魔数校验 → UUID 落盘 → 登记 importId →
     * EasyExcel 流式读（采样推断 + 全表计数）→ DDL 生成 → 表名冲突检测。
     * 解析失败时临时文件一并清理，不留半成品。
     */
    public ParseResult parse(LoginUser user, DsDatasource ds, MultipartFile file,
                             String sheetName, String tableNameInput) {
        // ① 基本校验
        if (file == null || file.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "请选择要导入的 Excel 文件");
        }
        String originalName = file.getOriginalFilename() == null ? "" : file.getOriginalFilename();
        if (!originalName.toLowerCase(Locale.ROOT).endsWith(".xlsx")) {
            throw new BizException(ErrorCode.INVALID_PARAM, "仅支持 .xlsx 文件");
        }
        if (file.getSize() > props.getMaxFileSize()) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    "文件超过大小上限（" + (props.getMaxFileSize() / 1024 / 1024) + "MB）");
        }
        try (InputStream in = file.getInputStream()) {
            if (!hasZipMagic(in)) {
                throw new BizException(ErrorCode.INVALID_PARAM, "文件不是有效的 .xlsx 格式");
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.INVALID_PARAM, "文件读取失败");
        }

        // ② 落盘临时文件（UUID 命名，无路径穿越面）
        String importId = java.util.UUID.randomUUID().toString();
        Path target = fileOf(importId);
        try (InputStream in = file.getInputStream()) {
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "临时文件保存失败");
        }

        try {
            // ③ 流式解析：表头 + 采样推断 + 全表计数
            SheetParse sp = parseSheet(target, sheetName);

            // ④ 登记行（importId 是后续提单 / 执行的唯一凭据）
            fileMapper.insert(TicketImportFile.builder()
                    .importId(importId)
                    .fileName(originalName)
                    .fileSize(file.getSize())
                    .sheetName(sp.selectedSheet())
                    .totalRows(sp.totalRows())
                    .columnsMeta(toJson(sp.payloadColumns()))
                    .status("UPLOADED")
                    .createdBy(user.userId())
                    .build());

            // ⑤ 目标表名（用户指定优先，缺省文件名派生）+ 冲突检测（默认拒绝 + 建议名）
            String tableName = IdentifierSanitizer.sanitizeTableName(
                    tableNameInput == null || tableNameInput.isBlank() ? originalName : tableNameInput);
            String suggested = IdentifierSanitizer.suggestUnique(tableName, name -> tableExists(ds, name));
            boolean conflict = !suggested.equals(tableName);

            String ddl = DdlBuilder.buildCreateTable(ds.getDbType(), ds.getSchemaName(),
                    suggested, sp.cols(), originalName);

            return new ParseResult(importId, originalName, file.getSize(), sp.sheetNames(),
                    sp.selectedSheet(), sp.totalRows(), sp.views(), sp.preview(), ddl,
                    tableName, conflict ? suggested : null, sp.warnings());
        } catch (BizException e) {
            deleteQuietly(target);
            throw e;
        } catch (Exception e) {
            deleteQuietly(target);
            log.warn("Excel 解析失败：{}", e.getMessage());
            throw new BizException(ErrorCode.INVALID_PARAM, "Excel 解析失败：" + e.getMessage());
        }
    }

    /** 提单时的重读推断（红线「服务端重做解析」：不信任解析预览接口的结论） */
    public SheetParse reparse(Path xlsx, String sheetName) {
        try {
            return parseSheet(xlsx, sheetName);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.INVALID_PARAM, "Excel 重新解析失败：" + e.getMessage());
        }
    }

    /** 磁盘路径：dir/{importId}.xlsx（importId 为 UUID，路径永不来自客户端） */
    public Path fileOf(String importId) {
        String dir = props.getDir() == null || props.getDir().isBlank()
                ? System.getProperty("java.io.tmpdir") + java.io.File.separator + "infocenter-import"
                : props.getDir();
        return Path.of(dir, importId + ".xlsx");
    }

    // ==================================================================
    // EasyExcel 解析内核（parse 与 submitImport 共用，保证两次结论一致）
    // ==================================================================

    /** 单 sheet 解析产物（package 可见：提单 / 执行复用同一产物，保证两次结论一致） */
    public record SheetParse(String selectedSheet, int sheetNo, List<String> sheetNames, long totalRows,
                      List<ImportColumnView> views, List<Map<String, Object>> payloadColumns,
                      List<DdlBuilder.Col> cols, String ddl, List<List<String>> preview,
                      List<String> warnings) {
    }

    /**
     * 流式读一个 sheet：固定首行为表头；采样前 N 行推断类型；全表同步计数。
     *
     * <p>用无头读（{@code headRowNumber(0)}）自己接首行：表头行不参与类型推断，
     * 列数以表头行为准，数据行按表头列数截断。空行不计入总行数。
     */
    private SheetParse parseSheet(Path xlsx, String sheetName) throws Exception {
        // ① sheet 清单（供前端切换）
        List<String> sheetNames = new ArrayList<>();
        try (var reader = EasyExcel.read(xlsx.toFile()).build()) {
            for (var s : reader.excelExecutor().sheetList()) {
                sheetNames.add(s.getSheetName());
            }
        }
        if (sheetNames.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "Excel 中没有任何 sheet");
        }
        String selected = sheetName == null || sheetName.isBlank() ? sheetNames.get(0) : sheetName;
        int sheetNo = sheetNames.indexOf(selected);
        if (sheetNo < 0) {
            throw new BizException(ErrorCode.INVALID_PARAM,
                    "sheet「" + sheetName + "」不存在，可选：" + sheetNames);
        }

        // ② 无头流式读：首行表头，其后采样 + 计数 + 预览
        final List<String> rawHeaders = new ArrayList<>();
        final List<List<Object>> samples = new ArrayList<>();
        final List<List<String>> preview = new ArrayList<>();
        final long[] totalRows = {0};
        final List<String> warnings = new ArrayList<>();
        final boolean[] headerDone = {false};

        ReadListener<Map<Integer, String>> listener = new ReadListener<>() {
            @Override
            public void invoke(Map<Integer, String> row, AnalysisContext context) {
                if (!headerDone[0]) {
                    readHeaderRow(row, rawHeaders, warnings, headerDone);
                    return;
                }
                if (isBlankRow(row)) {
                    return; // 空行不计
                }
                totalRows[0]++;
                if (totalRows[0] > props.getMaxRows()) {
                    throw new BizException(ErrorCode.INVALID_PARAM,
                            "数据行数超过上限 " + props.getMaxRows() + " 行，请精简后再导入");
                }
                if (samples.size() < props.getSampleRows()) {
                    samples.add(toValueList(row, rawHeaders.size()));
                }
                if (preview.size() < PREVIEW_ROWS) {
                    preview.add(toPreviewStrings(row, rawHeaders.size()));
                }
            }

            @Override
            public void doAfterAllAnalysed(AnalysisContext context) {
                // 全表计数完成
            }
        };
        try (ExcelReader reader = EasyExcel.read(xlsx.toFile()).build()) {
            ReadSheet sheet = EasyExcel.readSheet(sheetNo).headRowNumber(0)
                    .registerReadListener(listener).build();
            reader.read(sheet);
        }
        if (!headerDone[0]) {
            throw new BizException(ErrorCode.INVALID_PARAM, "sheet「" + selected + "」是空的");
        }

        // ③ 列名 sanitize + 重名消解（注意：原始表头 null = 空表头占位）
        List<String> names = new ArrayList<>();
        for (int i = 0; i < rawHeaders.size(); i++) {
            IdentifierSanitizer.SanitizedColumn sc = IdentifierSanitizer.sanitizeColumn(rawHeaders.get(i), i);
            names.add(sc.name());
        }
        List<String> deduped = IdentifierSanitizer.dedupeColumns(names);
        for (int i = 0; i < rawHeaders.size(); i++) {
            if (!deduped.get(i).equals(names.get(i))) {
                warnings.add("列「" + (rawHeaders.get(i) == null ? "" : rawHeaders.get(i))
                        + "」重名，已重命名为 " + deduped.get(i));
            }
        }
        // ④ 按列汇总采样值 → 类型推断
        List<DdlBuilder.Col> cols = new ArrayList<>();
        List<ImportColumnView> views = new ArrayList<>();
        List<Map<String, Object>> payloadColumns = new ArrayList<>();
        for (int c = 0; c < deduped.size(); c++) {
            List<Object> values = new ArrayList<>();
            for (List<Object> row : samples) {
                values.add(c < row.size() ? row.get(c) : null);
            }
            ExcelTypeInferencer.ColumnProfile prof = ExcelTypeInferencer.infer(values);
            DdlBuilder.Col col = DdlBuilder.Col.of(deduped.get(c), rawHeaders.get(c), prof);
            cols.add(col);
            views.add(new ImportColumnView(col.name(),
                    rawHeaders.get(c) == null ? "" : rawHeaders.get(c),
                    DdlBuilder.columnDbType(col, DbType.MYSQL), col.nullable()));
            Map<String, Object> pm = new LinkedHashMap<>();
            pm.put("name", col.name());
            pm.put("header", rawHeaders.get(c));
            pm.put("type", DdlBuilder.columnDbType(col, DbType.MYSQL));
            pm.put("nullable", col.nullable());
            payloadColumns.add(pm);
        }

        return new SheetParse(selected, sheetNo, sheetNames, totalRows[0], views, payloadColumns,
                cols, null, preview, warnings);
    }

    // ==================================================================
    // 目标库冲突检测（RO_READONLY 账号查 information_schema，与对象树同口径）
    // ==================================================================

    /** 目标 schema 中是否已存在同名表（大小写不敏感） */
    public boolean tableExists(DsDatasource ds, String tableName) {
        String sql;
        if (ds.getDbType() == DbType.SQLSERVER) {
            String schema = ds.getSchemaName() == null || ds.getSchemaName().isBlank()
                    ? "dbo" : ds.getSchemaName();
            sql = "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = '" + esc(schema)
                    + "' AND UPPER(TABLE_NAME) = '" + esc(tableName) + "'";
        } else {
            sql = "SELECT COUNT(*) FROM information_schema.tables "
                    + "WHERE table_schema = DATABASE() AND UPPER(table_name) = '" + esc(tableName) + "'";
        }
        QueryExecutor.Outcome out = queryExecutor.metadata(ds, sql, 15);
        if (!out.success()) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "检查目标表失败：" + (out.errorMsg() == null ? out.errorCode() : out.errorMsg()));
        }
        if (out.rows().isEmpty()) {
            return false;
        }
        Object v = out.rows().get(0).get(0);
        return v instanceof Number n ? n.longValue() > 0 : Boolean.parseBoolean(String.valueOf(v));
    }

    // ==================================================================
    // 内部工具
    // ==================================================================

    /** xlsx 魔数（zip 头 PK\x03\x04），防改扩展名绕过 */
    private boolean hasZipMagic(InputStream in) throws Exception {
        byte[] head = in.readNBytes(4);
        return head.length == 4 && head[0] == 'P' && head[1] == 'K'
                && head[2] == 0x03 && head[3] == 0x04;
    }

    /** 首行表头读取：去尾部空列，空表头占位（sanitize 时补 col_N） */
    private static void readHeaderRow(Map<Integer, String> row, List<String> out,
                                      List<String> warnings, boolean[] headerDone) {
        int last = -1;
        for (Map.Entry<Integer, String> e : row.entrySet()) {
            if (e.getValue() != null && !e.getValue().isBlank()) {
                last = Math.max(last, e.getKey());
            }
        }
        if (last < 0) {
            return; // 空行跳过，等下一行当表头
        }
        for (int i = 0; i <= last; i++) {
            String h = row.get(i) == null ? "" : String.valueOf(row.get(i)).trim();
            if (h.isEmpty()) {
                out.add(null); // 空表头占位，sanitize 时补 col_N
            } else {
                out.add(h);
            }
        }
        if (out.isEmpty()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "首行没有表头（平台固定首行为表头）");
        }
        headerDone[0] = true;
    }

    /** 行是否全空（不计入总行数） */
    static boolean isBlankRow(Map<Integer, String> row) {
        if (row == null || row.isEmpty()) {
            return true;
        }
        for (String v : row.values()) {
            if (v != null && !v.isBlank()) {
                return false;
            }
        }
        return true;
    }

    /** 按表头列数取值（截断多余列，缺列补 null）—— 类型推断输入 */
    static List<Object> toValueList(Map<Integer, String> row, int columnCount) {
        List<Object> out = new ArrayList<>(columnCount);
        for (int i = 0; i < columnCount; i++) {
            String s = row.get(i);
            out.add(s == null || s.isBlank() ? null : s);
        }
        return out;
    }

    /** 预览行：值统一转字符串，空单元格转空串 */
    private static List<String> toPreviewStrings(Map<Integer, String> row, int columnCount) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < columnCount; i++) {
            String s = row.get(i);
            out.add(s == null ? "" : s);
        }
        return out;
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("'", "''");
    }

    private void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (Exception e) {
            log.warn("临时文件删除失败：{}", p, e);
        }
    }

    private String toJson(Object o) {
        try {
            return objectMapper.writeValueAsString(o);
        } catch (Exception e) {
            return null;
        }
    }
}
