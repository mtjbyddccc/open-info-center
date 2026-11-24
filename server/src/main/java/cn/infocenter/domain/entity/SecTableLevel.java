package cn.infocenter.domain.entity;

import cn.infocenter.domain.enums.SecurityLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 敏感表分级（{@code sec_table_level}）—— 表级安全分级 L1~L4 + 运维等级预留。
 *
 * <p><b>关联键</b>：库已纳管时 {@code dsId} 必填（判定直接命中）；未纳管时 {@code dsId=NULL}
 * 仅作台账（按 {@code db_name + tableName} 关联），数据源纳管后回填。
 *
 * <p><b>等级与分项的关系</b>：{@link #securityLevel} 是最终等级（= 三个分项就高，
 * 允许管理员手动上调、不允许下调）；{@link #hasPersonalInfo} 等分项字段只作追溯
 * 与后续细粒度规则的输入，不直接参与判定。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SecTableLevel {

    /** 主键 */
    private Long id;

    /** → ds_datasource.id；库未纳管时 NULL（台账） */
    private Long dsId;

    /** 库名（与 ds_datasource.db_name 对齐） */
    private String dbName;

    /** 小写纯表名（判定匹配键） */
    private String tableName;

    /** 表中文名及注释 */
    private String tableComment;

    /** 所属系统（WMS/OMS/数据中台…） */
    private String systemName;

    /** 最终安全级别（L1 公开 / L2 内部 / L3 秘密 / L4 机密） */
    private SecurityLevel securityLevel;

    /** 是否含个人信息及类型：NULL=无，L3/L4=该部分敏感度 */
    private SecurityLevel hasPersonalInfo;

    /** 是否含敏感个人信息：NULL=无，L4=机密 */
    private SecurityLevel hasSensitiveInfo;

    /** 是否涉商业秘密：NULL=无，L2/L3/L4=该部分敏感度 */
    private SecurityLevel hasTradeSecret;

    /** 判定备注 */
    private String securityRemark;

    /** 所属中心名（适用范围维度，与 sys_user.center_name 比对） */
    private String centerName;

    /** 部门编码（预留，当前为空） */
    private String deptCode;

    /** 运维等级 L1~L4（预留，不参与判定） */
    private String opsLevel;

    /** 影响程度（预留） */
    private String opsImpact;

    /** 恢复难易程度（预留） */
    private String opsRecover;

    /** ACTIVE 参与判定 / DISABLED 停用 */
    private String status;

    /** 备注 */
    private String remark;

    /** 最近更新人 */
    private Long updatedBy;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /** 是否生效（参与判定） */
    public boolean isActive() {
        return "ACTIVE".equalsIgnoreCase(status);
    }
}
