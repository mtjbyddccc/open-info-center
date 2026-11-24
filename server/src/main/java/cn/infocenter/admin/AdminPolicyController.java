package cn.infocenter.admin;

import cn.infocenter.admin.dto.AdminDtos.PolicyMatrixItem;
import cn.infocenter.admin.dto.AdminRequests.UpdatePolicyRequest;
import cn.infocenter.audit.AuditService;
import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.domain.entity.PolicyApprovalMatrix;
import cn.infocenter.domain.entity.SysUser;
import cn.infocenter.domain.enums.AuditAction;
import cn.infocenter.domain.enums.AuditBizType;
import cn.infocenter.domain.enums.AuditCategory;
import cn.infocenter.domain.enums.DsTier;
import cn.infocenter.domain.enums.StmtClass;
import cn.infocenter.mapper.PolicyApprovalMatrixMapper;
import cn.infocenter.mapper.SysUserMapper;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import cn.infocenter.security.RequiresPerm;
import jakarta.validation.Valid;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 审批策略矩阵（契约见 `server/api/05-admin.md` §6）。
 *
 * <p>矩阵是「库分级 × 语句类别 → 需要几个人审批」的唯一真相，判定内核按
 * {@code (dsTier, stmtClass)} 等值查一行。因此这里的写约束必须硬：
 * <ul>
 *   <li>{@code minApprovers=0}（免审批）<b>只允许</b>出现在 {@code L1 + NORMAL} ——
 *       放开这条等于允许「把 L3 核心生产库改成免审批」，是最危险的单点；</li>
 *   <li>{@code L1} 的两个非只读行强制 {@code minApprovers >= 2 && requireOwner=true} ——
 *       核心库的写操作至少要双人会签且有数据 Owner 在场；</li>
 *   <li>{@code dsTier / stmtClass} 不可改：组合即唯一键，改等于删行重建。</li>
 * </ul>
 *
 * <p><b>不影响在途工单</b>：矩阵改了只影响<b>新提交</b>的工单。已提工单的
 * {@code stmtClass / minApprovers / requireOwner} 是提交时的快照，不回溯重算 ——
 * 否则今天把矩阵调严，上周已批的工单会突然变成「审批人不够」。
 */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminPolicyController {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final PolicyApprovalMatrixMapper matrixMapper;
    private final SysUserMapper sysUserMapper;
    private final AuditService auditService;

    public AdminPolicyController(PolicyApprovalMatrixMapper matrixMapper,
                                 SysUserMapper sysUserMapper,
                                 AuditService auditService) {
        this.matrixMapper = matrixMapper;
        this.sysUserMapper = sysUserMapper;
        this.auditService = auditService;
    }

    /** 查看全部 9 行（L1/L2/L3 × READ_ONLY/NORMAL/HIGH_RISK） */
    @GetMapping("/policy-matrix")
    @RequiresPerm(ClientPerms.CFG)
    public ApiResponse<List<PolicyMatrixItem>> list() {
        List<PolicyApprovalMatrix> rows = matrixMapper.selectAll();
        List<PolicyMatrixItem> items = new ArrayList<>();
        if (rows == null) {
            return ApiResponse.ok(items);
        }
        for (PolicyApprovalMatrix m : rows) {
            items.add(toItem(m));
        }
        return ApiResponse.ok(items);
    }

    /**
     * 逐行修改矩阵。
     *
     * <p>审计动作按语义区分：{@code enabled} 翻转记 {@code ENABLE/DISABLE}，
     * 否则记 {@code UPDATE}；{@code extra} 记录每个字段的 from/to。
     */
    @PutMapping("/policy-matrix/{id}")
    @RequiresPerm(ClientPerms.CFG)
    @Transactional
    public ApiResponse<PolicyMatrixItem> update(@PathVariable Long id,
                                                @Valid @RequestBody UpdatePolicyRequest req) {
        LoginUser me = CurrentUserHolder.require();
        PolicyApprovalMatrix before = matrixMapper.selectById(id);
        if (before == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "策略矩阵行不存在：" + id);
        }

        int minApprovers = req.minApprovers();
        boolean requireOwner = req.requireOwner();

        // 约束 ①：免审批只允许 L1（开发测试库）+ NORMAL
        if (minApprovers == 0
                && !(before.getDsTier() == DsTier.L1 && before.getStmtClass() == StmtClass.NORMAL)) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "minApprovers=0（免审批）仅允许用于 L1 开发测试库 + NORMAL，当前是 "
                            + before.getDsTier() + " + " + before.getStmtClass());
        }
        // 约束 ②：L3（核心生产库）非只读行至少双人会签且必须有 Owner
        boolean l3Write = before.getDsTier() == DsTier.L3 && before.getStmtClass() != StmtClass.READ_ONLY;
        if (l3Write && (minApprovers < 2 || !requireOwner)) {
            throw new BizException(ErrorCode.RULE_VIOLATION,
                    "L3 核心生产库的写操作必须 minApprovers ≥ 2 且 requireOwner=true");
        }

        boolean beforeEnabled = Boolean.TRUE.equals(before.getEnabled());
        Boolean newEnabled = req.enabled();
        boolean enabledChanged = newEnabled != null && newEnabled != beforeEnabled;

        PolicyApprovalMatrix patch = PolicyApprovalMatrix.builder()
                .id(id)
                .minApprovers(minApprovers)
                .requireOwner(requireOwner)
                .notifyAuditors(req.notifyAuditors())
                .enabled(newEnabled)
                .updatedBy(me.userId())
                .build();
        matrixMapper.update(patch);

        String action = enabledChanged
                ? (Boolean.TRUE.equals(newEnabled) ? AuditAction.ENABLE : AuditAction.DISABLE)
                : AuditAction.UPDATE;
        String extra = "{\"minApprovers\":{\"from\":" + before.getMinApprovers() + ",\"to\":" + minApprovers + "},"
                + "\"requireOwner\":{\"from\":" + Boolean.TRUE.equals(before.getRequireOwner())
                + ",\"to\":" + requireOwner + "}}";

        auditService.recordConfig(AuditCategory.POLICY, action, AuditBizType.POLICY,
                id, before.getDsTier() + "/" + before.getStmtClass(), null, null,
                before.getMinApprovers() + "/" + Boolean.TRUE.equals(before.getRequireOwner()),
                minApprovers + "/" + requireOwner,
                req.reason(), extra, me);

        return ApiResponse.ok(toItem(matrixMapper.selectById(id)));
    }

    // ------------------------------------------------------------------

    private PolicyMatrixItem toItem(PolicyApprovalMatrix m) {
        String updatedByName = null;
        if (m.getUpdatedBy() != null) {
            SysUser u = sysUserMapper.selectById(m.getUpdatedBy());
            updatedByName = u == null ? null : u.getName();
        }
        return new PolicyMatrixItem(
                m.getId(),
                m.getDsTier() == null ? null : m.getDsTier().name(),
                m.getStmtClass() == null ? null : m.getStmtClass().name(),
                m.getMinApprovers() == null ? 0 : m.getMinApprovers(),
                Boolean.TRUE.equals(m.getRequireOwner()),
                Boolean.TRUE.equals(m.getNotifyAuditors()),
                Boolean.TRUE.equals(m.getEnabled()),
                updatedByName,
                m.getUpdatedAt() == null ? null : m.getUpdatedAt().format(TS));
    }
}
