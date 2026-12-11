package cn.infocenter.excelimport;

import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.common.web.ClientIp;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.entity.SysUserDsGrant;
import cn.infocenter.domain.entity.Ticket;
import cn.infocenter.domain.entity.TicketImportProgress;
import cn.infocenter.domain.enums.DsStatus;
import cn.infocenter.excelimport.dto.ExcelImportDtos.ImportProgressView;
import cn.infocenter.excelimport.dto.ExcelImportDtos.ParseResult;
import cn.infocenter.mapper.DsDatasourceMapper;
import cn.infocenter.mapper.SysUserDsGrantMapper;
import cn.infocenter.mapper.TicketApproverMapper;
import cn.infocenter.mapper.TicketImportProgressMapper;
import cn.infocenter.mapper.TicketMapper;
import cn.infocenter.query.QueryExecutor;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import cn.infocenter.security.RequiresPerm;
import cn.infocenter.ticket.TicketService;
import cn.infocenter.ticket.dto.TicketDtos.TicketView;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Excel 导入域接口（V24，3 个接口，契约见 `server/api/07-excel-import.md`）。
 *
 * <p>分层约定与 TicketController 一致：本类只做参数绑定、权限点声明与当前用户提取；
 * 业务语义（落盘解析、提单判定、异步执行）全部下沉 Service / Executor。
 *
 * <p>权限点：上传解析 / 提单 / 执行复用 {@code submit}（Excel 导入本质 = 提交一张建表变更工单）；
 * 审批复用工单域 approve 链路；进度查询登录即可（可见性与工单详情同口径）。
 */
@RestController
@RequestMapping("/api/v1")
public class ExcelImportController {

    private static final java.time.format.DateTimeFormatter DATE_TIME =
            java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ExcelImportService excelImportService;
    private final TicketService ticketService;
    private final DsDatasourceMapper dsMapper;
    private final SysUserDsGrantMapper grantMapper;
    private final TicketMapper ticketMapper;
    private final cn.infocenter.mapper.TicketImportProgressMapper progressMapper;

    public ExcelImportController(ExcelImportService excelImportService,
                                 TicketService ticketService,
                                 DsDatasourceMapper dsMapper,
                                 SysUserDsGrantMapper grantMapper,
                                 TicketMapper ticketMapper,
                                 cn.infocenter.mapper.TicketImportProgressMapper progressMapper) {
        this.excelImportService = excelImportService;
        this.ticketService = ticketService;
        this.dsMapper = dsMapper;
        this.grantMapper = grantMapper;
        this.ticketMapper = ticketMapper;
        this.progressMapper = progressMapper;
    }

    // ------------------------------------------------------------------
    // 上传 + 解析预览
    // ------------------------------------------------------------------

    /**
     * 上传 + 解析预览（multipart/form-data）。
     *
     * <p>动作：校验 → UUID 落盘 → EasyExcel 流式读（采样推断 + 全表计数）→
     * 生成 DDL 预览 → 表名冲突检测。返回 importId 供提单使用。
     */
    @org.springframework.web.bind.annotation.PostMapping("/datasources/{dsId}/excel-import/parse")
    @RequiresPerm(ClientPerms.SUBMIT)
    public ApiResponse<cn.infocenter.excelimport.dto.ExcelImportDtos.ParseResult> parse(
            @PathVariable Long dsId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "sheetName", required = false) String sheetName,
            @RequestParam(value = "tableName", required = false) String tableName) {
        LoginUser me = cn.infocenter.security.CurrentUserHolder.require();
        DsDatasource ds = requireSubmitDs(me.userId(), dsId);
        return ApiResponse.ok(excelImportService.parse(me, ds, file, sheetName, tableName));
    }

    // ------------------------------------------------------------------
    // 提单
    // ------------------------------------------------------------------

    /** Excel 导入提单（复用工单审批链路；审批规则跟随目标库 tier 矩阵）。 */
    @org.springframework.web.bind.annotation.PostMapping("/tickets/excel-import")
    @RequiresPerm(ClientPerms.SUBMIT)
    public ApiResponse<TicketView> submitImport(
            @Valid @RequestBody cn.infocenter.excelimport.dto.ExcelImportDtos.SubmitImportRequest req,
            jakarta.servlet.http.HttpServletRequest request) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(ticketService.submitImport(me, req,
                ClientIp.of(request), me.clientVersion()));
    }

    // ------------------------------------------------------------------
    // 进度查询
    // ------------------------------------------------------------------

    /**
     * 导入执行进度查询（前端轮询，建议 1s 间隔）。
     *
     * <p>可见性与工单详情同口径：提交人 / 审批人 / 持 approve 权限者。
     * 进度行尚未创建（工单还没执行）返回 phase=PENDING。
     */
    @org.springframework.web.bind.annotation.GetMapping("/tickets/{ticketNo}/import-progress")
    public ApiResponse<cn.infocenter.excelimport.dto.ExcelImportDtos.ImportProgressView> importProgress(
            @PathVariable String ticketNo) {
        LoginUser me = CurrentUserHolder.require();
        Ticket t = ticketMapper.selectByNo(ticketNo);
        if (t == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "工单不存在：" + ticketNo);
        }
        // 可见性：提交人 / 审批人 / approve 权限（与工单详情 assertVisible 同口径）
        boolean visible = me.userId().equals(t.getCreatedBy())
                || me.hasPerm(ClientPerms.APPROVE);
        if (!visible) {
            throw new BizException(ErrorCode.PERM_DENIED, "你没有查看该工单的权限");
        }
        cn.infocenter.domain.entity.TicketImportProgress p = progressMapper.selectByTicketId(t.getId());
        if (p == null) {
            return ApiResponse.ok(new cn.infocenter.excelimport.dto.ExcelImportDtos.ImportProgressView(
                    t.getTicketNo(), t.getStatus() == null ? null : t.getStatus().name(),
                    "PENDING", 0, 0, 0, 0, null, null, null, null));
        }
        long total = p.getTotalRows() == null ? 0 : p.getTotalRows();
        long imported = p.getImportedRows() == null ? 0 : p.getImportedRows();
        int percent = "SUCCESS".equals(p.getPhase()) ? 100
                : (total <= 0 ? 0 : (int) Math.min(100, imported * 100 / total));
        return ApiResponse.ok(new cn.infocenter.excelimport.dto.ExcelImportDtos.ImportProgressView(
                t.getTicketNo(),
                t.getStatus() == null ? null : t.getStatus().name(),
                p.getPhase(),
                total,
                imported,
                p.getFailedRows() == null ? 0 : p.getFailedRows(),
                percent,
                p.getSpeedRowsPerSec(),
                p.getErrorMsg(),
                p.getStartedAt() == null ? null : p.getStartedAt().format(DATE_TIME),
                p.getFinishedAt() == null ? null : p.getFinishedAt().format(DATE_TIME)));
    }

    // ------------------------------------------------------------------
    // 内部校验
    // ------------------------------------------------------------------

    /** 数据源存在 + 启用 + 当前用户 can_submit（写操作授权闸门） */
    private DsDatasource requireSubmitDs(Long userId, Long dsId) {
        DsDatasource ds = dsMapper.selectById(dsId);
        if (ds == null || ds.getDeletedAt() != null) {
            throw new BizException(ErrorCode.NOT_FOUND, "数据源不存在：" + dsId);
        }
        if (ds.getStatus() != DsStatus.ENABLED) {
            throw new BizException(ErrorCode.DATASOURCE_DENIED, "数据源已停用，暂不可提交导入");
        }
        List<SysUserDsGrant> grants = grantMapper.selectByUserAndDs(userId, dsId);
        boolean allowed = grants != null && grants.stream().anyMatch(g -> Boolean.TRUE.equals(g.getCanSubmit()));
        if (!allowed) {
            throw new BizException(ErrorCode.DATASOURCE_DENIED,
                    "你对这个数据源没有提交工单的权限，请联系管理员授权");
        }
        return ds;
    }
}
