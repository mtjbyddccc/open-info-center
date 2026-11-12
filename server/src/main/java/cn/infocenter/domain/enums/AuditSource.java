package cn.infocenter.domain.enums;

/**
 * 审计记录来源（{@code audit_*.source}）。
 *
 * <p>{@link #SERVER} 是权威来源（服务端写入）；{@link #CLIENT} 为客户端上报；
 * {@link #DB} 与 {@link #RECONCILED} 为二阶段的双源对账预留。
 */
public enum AuditSource {

    /** 服务端写入（权威） */
    SERVER("服务端"),
    /** 客户端上报 */
    CLIENT("客户端"),
    /** 数据库侧采集（二阶段） */
    DB("数据库侧"),
    /** 双源对账后的修正记录（二阶段） */
    RECONCILED("对账修正");

    private final String desc;

    AuditSource(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }
}
