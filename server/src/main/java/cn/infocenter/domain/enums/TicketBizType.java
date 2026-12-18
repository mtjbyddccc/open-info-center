package cn.infocenter.domain.enums;

/**
 * 工单业务类型（{@code ticket.biz_type}）。
 *
 * <p>注意与 {@link AuditBizType} 区分：那是「被操作对象的类型」，
 * 这里的 {@code CHANGE}/{@code EXPORT} 是「工单自身的业务类型」。
 */
public enum TicketBizType {

    /** 变更工单 */
    CHANGE("变更工单"),
    /** 导出审批工单（复用同一套表，D10） */
    EXPORT("导出审批"),
    /** 运维操作报备工单（V14：运维高权限操作留痕，无 SQL 环节，审批通过即归档 ops_operation_log） */
    OPS("运维操作报备"),
    /** 口径审核工单（V16：指标口径新增/修改/删除交叉审核，通过后自动落库 + 推 OM） */
    CALIBER("口径审核"),
    /** 计算参数审核工单（V22：计算参数台账新增/修改/删除交叉审核，通过后自动落库；不推 OM） */
    CALC_PARAM("计算参数审核"),
    /** Excel 导入建表工单（V24：上传 .xlsx → 解析推断列型 → 审批 → 异步建表 + 分批写入，进度可轮询） */
    IMPORT("Excel导入建表"),
    /** 指标台账审核工单（V25：指标发布/回滚单人审核，approve 后由 MetricRegistryService 事务内发布/回拨指针；不推 OM） */
    METRIC("指标审核");

    private final String desc;

    TicketBizType(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }
}
