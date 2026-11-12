package cn.infocenter.domain.enums;

/**
 * 单条语句的执行结果状态（{@code ticket_sql.exec_status}）。
 */
public enum ExecStatus {

    /** 待执行 */
    PENDING("待执行"),
    /** 执行成功 */
    SUCCESS("成功"),
    /** 执行失败 */
    FAILED("失败"),
    /** 被跳过（含 DDL 断点后停止执行的后续语句） */
    SKIPPED("已跳过");

    private final String desc;

    ExecStatus(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }
}
