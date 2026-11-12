package cn.infocenter.datasource.dto;

import java.util.List;

/**
 * 数据源视图（下发给客户端的清单项）。
 *
 * <p><b>模型 B 关键点：这里没有任何凭证字段。</b>
 * 客户端拿不到数据库账号密码，所有 SQL 都由服务端代为执行。
 * 凭证（{@code ds_credential}）只在服务端解密使用，
 * 且 {@code RW_EXEC} / {@code RW_ADMIN} 账号<b>永不下发</b>。
 *
 * @param id                 数据源 ID
 * @param dsCode             业务编码
 * @param dsName             显示名
 * @param dbType             数据库类型（MYSQL / SQLSERVER）
 * @param host               主机地址
 * @param port               端口
 * @param dbName             库名
 * @param tier               安全分级（L1 / L2 / L3）
 * @param exportRowThreshold 导出行数阈值（超过需走导出审批）
 * @param canQuery           当前用户是否可查询
 * @param canSubmit          当前用户是否可提单
 * @param grantedTables      已授权的表名列表（{@code ["*"]} 表示整库）
 * @param remark             备注
 */
public record DataSourceView(
        Long id,
        String dsCode,
        String dsName,
        String dbType,
        String host,
        int port,
        String dbName,
        String tier,
        int exportRowThreshold,
        boolean canQuery,
        boolean canSubmit,
        List<String> grantedTables,
        String remark) {
}
