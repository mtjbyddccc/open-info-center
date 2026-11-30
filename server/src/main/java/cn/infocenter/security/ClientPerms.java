package cn.infocenter.security;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 客户端功能权限点短码 —— <b>服务端与客户端的唯一真相来源</b>。
 *
 * <p>与 {@code client/src/mock/seed.ts} 的 {@code PERMS} 数组一一对应（11 个短码）。
 * Phase 1 没有权限点字典表（D15 瘦身），功能权限按 {@code role_code} 在代码里枚举。
 *
 * <p>三个维度互相正交：
 * <ul>
 *   <li><b>L-A</b> 本类：角色 → 功能权限点（能不能用这个功能）</li>
 *   <li><b>L-B</b> {@code sys_user_ds_grant}：人 × 库 × 表（能碰哪些数据）</li>
 *   <li><b>L-C</b> Grant 免审授权体系（Phase 1 已砍，D2）</li>
 * </ul>
 */
public final class ClientPerms {

    private ClientPerms() {
    }

    /** SQL 工作台（直连查询） */
    public static final String WB = "wb";
    /** 结果导出（CSV / Excel） */
    public static final String EXPORT = "export";
    /** 提交变更工单 */
    public static final String SUBMIT = "submit";
    /** 审批工单（通过 / 驳回） */
    public static final String APPROVE = "approve";
    /** 审计日志查询 */
    public static final String AUDIT = "audit";
    /** 用户与角色管理 */
    public static final String USERMGR = "usermgr";
    /** 角色权限配置 */
    public static final String ROLE = "role";
    /** 用户数据源授权 */
    public static final String GRANT = "grant";
    /** 数据源管理 */
    public static final String DS = "ds";
    /** 审核人配置 */
    public static final String AUDITOR = "auditor";
    /** 系统参数 */
    public static final String CFG = "cfg";
    /** 运维审计（运维操作报备的审核与查看） */
    public static final String OPSAUDIT = "opsaudit";
    /** 数据治理（指标口径台账维护 + OM 同步） */
    public static final String GOVERNANCE = "governance";

    /** 全部权限点（有序，与客户端字典顺序一致） */
    public static final List<String> ALL = List.of(
            WB, EXPORT, SUBMIT, APPROVE, AUDIT,
            USERMGR, ROLE, GRANT, DS, AUDITOR, CFG,
            OPSAUDIT, GOVERNANCE);

    /** 短码 → 中文描述 */
    private static final Map<String, String> DESCRIPTIONS = new LinkedHashMap<>();

    static {
        DESCRIPTIONS.put(WB, "SQL 工作台（直连查询）");
        DESCRIPTIONS.put(EXPORT, "结果导出（CSV / Excel）");
        DESCRIPTIONS.put(SUBMIT, "提交变更工单");
        DESCRIPTIONS.put(APPROVE, "审批工单（通过 / 驳回）");
        DESCRIPTIONS.put(AUDIT, "审计日志查询");
        DESCRIPTIONS.put(USERMGR, "用户与角色管理");
        DESCRIPTIONS.put(ROLE, "角色权限配置");
        DESCRIPTIONS.put(GRANT, "用户数据源授权");
        DESCRIPTIONS.put(DS, "数据源管理");
        DESCRIPTIONS.put(AUDITOR, "审核人配置");
        DESCRIPTIONS.put(CFG, "系统参数");
        DESCRIPTIONS.put(OPSAUDIT, "运维审计（运维操作报备的审核与查看）");
        DESCRIPTIONS.put(GOVERNANCE, "数据治理（指标口径台账维护）");
    }

    /** 取中文描述，未登记的短码原样返回 */
    public static String describe(String perm) {
        return DESCRIPTIONS.getOrDefault(perm, perm);
    }
}
