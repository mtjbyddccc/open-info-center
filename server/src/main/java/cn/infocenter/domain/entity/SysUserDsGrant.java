package cn.infocenter.domain.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 用户授权（{@code sys_user_ds_grant}）—— 人 × 库 × 表。
 *
 * <p><b>这是第一道闸门</b>：没授权 = 完全看不见 —— 不下发数据源清单、不下发只读凭证、
 * 提单页不可选、服务端二次校验直接拒绝。
 *
 * <p>一行 = 一条「人 × 库 × 表」的授权。<b>授权粒度只到表级</b>：不做行级、不做列级，
 * 一张表要么给要么不给。
 *
 * <p><b>匹配规则（应用层强制）</b>：{@code tableName} 为 {@code '*'} 表示该库全部表；
 * 具体表名行优先于 {@code '*'} 行；两条行都命中且取值冲突时取更严者（任一为 0 则该能力为 0）。
 *
 * <p><b>授权位联动</b>：{@code canSubmit=true} 自动开 {@code canQuery}（能提单必然能查）；
 * {@code canQuery=false} 联动关 {@code canSubmit}（关查询联动关提单）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SysUserDsGrant {

    /** 主键 */
    private Long id;

    /** 用户 ID（→ sys_user.id） */
    private Long userId;

    /** 数据源 ID（→ ds_datasource.id） */
    private Long dsId;

    /** 表名；'*' 表示该库全部表 */
    private String tableName;

    /** 是否可查询：true=可查询（下发只读凭证） */
    private Boolean canQuery;

    /** 是否可提单：true=可提单（提交变更工单 / 导出申请） */
    private Boolean canSubmit;

    /** 授权人（→ sys_user.id），可空 */
    private Long grantedBy;

    /** 首次授权时间 */
    private LocalDateTime grantedAt;

    /** 最近调整时间 */
    private LocalDateTime updatedAt;
}
