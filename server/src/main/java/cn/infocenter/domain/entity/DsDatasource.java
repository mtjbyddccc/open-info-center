package cn.infocenter.domain.entity;

import cn.infocenter.domain.enums.DbType;
import cn.infocenter.domain.enums.DsStatus;
import cn.infocenter.domain.enums.DsTier;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 数据源（{@code ds_datasource}）—— 平台纳管的业务库接入配置。
 *
 * <p>用途：描述一个可访问的数据库（主机 / 端口 / 库名），并携带审批与放行策略所需的库级参数。
 * 账号本身不在本表，见 {@link DsCredential}。
 *
 * <p>关键约束：
 * <ul>
 *   <li>{@code ds_code} 业务编码唯一（{@code uk_ds_code}），全局唯一不可重复；</li>
 *   <li>{@code tier} 是审批判定的第一维（L1 开发测试 / L2 一般业务 / L3 核心生产，数字越大越敏感），
 *       分级变更必须写审计日志，L3↔L1 跨级变更属敏感操作；</li>
 *   <li>{@code is_stmt_whitelist_enabled} 是语句放行名单的止血阀：
 *       1=命中放行名单的语句免审放行，0=全部语句每次都审批（忽略放行名单），可按库灰度与一键关停；</li>
 *   <li>{@code exportRowThreshold} 导出超过该行数须走 EXPORT 工单审批；</li>
 *   <li>{@code deletedAt} 非空即已软删除，列表类查询只取未删除行。</li>
 * </ul>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DsDatasource {

    /** 主键 */
    private Long id;

    /** 业务编码，如 prod-order-db */
    private String dsCode;

    /** 显示名 */
    private String dsName;

    /** MYSQL/SQLSERVER */
    private DbType dbType;

    /** 主机地址或 IP */
    private String host;

    /** MySQL 3306 / SQL Server 1433 */
    private Integer port;

    /** 库名（SQL Server 为 database） */
    private String dbName;

    /** SQL Server schema；MySQL 恒 NULL */
    private String schemaName;

    /** L1 开发测试 / L2 一般业务 / L3 核心生产（数字越大越敏感） */
    private DsTier tier;

    /** ENABLED/DISABLED */
    private DsStatus status;

    /** 导出超此行数走 EXPORT 工单审批 */
    private Integer exportRowThreshold;

    /** 1=启用语句放行名单；0=全部语句每次都审批 */
    private Boolean isStmtWhitelistEnabled;

    /** 只读凭证来源 IP 白名单，逗号分隔或 CIDR */
    private String roIpWhitelist;

    /** 连接超时时间（秒） */
    private Integer connectTimeoutSec;

    /** 连接池最大连接数 */
    private Integer maxConnections;

    /** 备注 */
    private String remark;

    /** 创建人（→ sys_user.id） */
    private Long createdBy;

    /** 创建时间 */
    private LocalDateTime createdAt;

    /** 更新人（→ sys_user.id） */
    private Long updatedBy;

    /** 更新时间 */
    private LocalDateTime updatedAt;

    /** 软删除 */
    private LocalDateTime deletedAt;
}
