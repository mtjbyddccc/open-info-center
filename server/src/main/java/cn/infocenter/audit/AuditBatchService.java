package cn.infocenter.audit;

import cn.infocenter.audit.dto.AuditReportRequests.BatchQueryLogReport;
import cn.infocenter.audit.dto.AuditReportRequests.BatchReportResult;
import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.domain.entity.AuditQueryBatch;
import cn.infocenter.domain.entity.AuditQueryLog;
import cn.infocenter.domain.entity.DsDatasource;
import cn.infocenter.domain.entity.SysUserDsGrant;
import cn.infocenter.domain.enums.AuditSource;
import cn.infocenter.mapper.AuditQueryBatchMapper;
import cn.infocenter.mapper.AuditQueryLogMapper;
import cn.infocenter.mapper.DsDatasourceMapper;
import cn.infocenter.mapper.SysUserDsGrantMapper;
import cn.infocenter.query.dto.QueryRequests.AuditQueryLogReport;
import cn.infocenter.security.LoginUser;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * 查询日志批量补报（契约见 `server/api/04-audit.md` §4）。
 *
 * <p><b>为什么单独一个服务</b>：批量通道与单条上报（{@code POST /query/audit}）有三处不同语义，
 * 混在一起容易互相污染：
 * <ol>
 *   <li><b>幂等</b>：按 {@code clientBatchId + userId} 去重，重发整批返回成功且不重复入库；</li>
 *   <li><b>整批拒收</b>：批内只要有 1 条指向未授权数据源，<b>整批</b>拒收（{@code 40302}）——
 *       不做「好的入库、坏的丢弃」，否则伪造审计可以靠「掺沙子」绕过；</li>
 *   <li><b>先校验后写</b>：全部校验通过才开始插入，避免半批落库。</li>
 * </ol>
 *
 * <p><b>幂等键落在批次表上</b>：{@code uk_user_batch (user_id, client_batch_id)} 在
 * {@code audit_query_batch} 而不是日志表 —— 一批含多条日志，唯一键放日志表第二行就会撞键。
 * 并发下靠该唯一键兜底：两个相同批次同时到达，事务串行化后其中一个抛
 * {@link DuplicateKeyException} 并整批回滚，另一个正常写入。
 *
 * <p><b>身份字段一律服务端补全</b>：{@code userName / deptName / dsName / ip} 不接收客户端传值，
 * 客户端即使伪造也写不进快照列。
 */
@Service
public class AuditBatchService {

    private static final DateTimeFormatter INPUT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AuditQueryLogMapper queryLogMapper;
    private final AuditQueryBatchMapper batchMapper;
    private final DsDatasourceMapper dsMapper;
    private final SysUserDsGrantMapper grantMapper;

    public AuditBatchService(AuditQueryLogMapper queryLogMapper,
                             AuditQueryBatchMapper batchMapper,
                             DsDatasourceMapper dsMapper,
                             SysUserDsGrantMapper grantMapper) {
        this.queryLogMapper = queryLogMapper;
        this.batchMapper = batchMapper;
        this.dsMapper = dsMapper;
        this.grantMapper = grantMapper;
    }

    /**
     * 批量补报查询日志。
     *
     * @param user 当前登录用户（身份快照来源）
     * @param req  批次号 + 日志条目
     * @param ip   客户端 IP（服务端从连接获取，不信任请求体）
     */
    @Transactional
    public BatchReportResult report(LoginUser user, BatchQueryLogReport req, String ip) {
        int size = req.logs().size();

        // ① 幂等快速路径：同一用户同一批次已登记 → 整批跳过（客户端重试是正常行为，不报错）
        if (batchMapper.countByUserAndBatch(user.userId(), req.clientBatchId()) > 0) {
            return new BatchReportResult(0, size);
        }

        // ② 先整批校验（任何一条不过 → 全批拒收，不落半批）
        for (AuditQueryLogReport item : req.logs()) {
            DsDatasource ds = dsMapper.selectById(item.dsId());
            if (ds == null || ds.getDeletedAt() != null) {
                throw new BizException(ErrorCode.DATASOURCE_DENIED,
                        "批内含不存在的数据源（dsId=" + item.dsId() + "），整批拒收");
            }
            requireQueryGrant(user.userId(), item.dsId(), item.tableName());
        }

        // ③ 登记批次（唯一键在这里拦并发重复）。撞键 = 另一个相同批次刚写入 → 按重复处理
        AuditQueryBatch batch = AuditQueryBatch.builder()
                .clientBatchId(req.clientBatchId())
                .userId(user.userId())
                .userName(user.name())
                .logCount(size)
                .source(AuditSource.CLIENT.name())
                .ip(ip)
                .clientVersion(user.clientVersion())
                .build();
        try {
            batchMapper.insert(batch);
        } catch (DuplicateKeyException e) {
            // 并发下另一个相同批次已提交：本事务回滚，语义等同「幂等命中」
            return new BatchReportResult(0, size);
        }

        // ④ 全部通过后写入日志
        for (AuditQueryLogReport item : req.logs()) {
            DsDatasource ds = dsMapper.selectById(item.dsId());
            LocalDateTime eventTime = parseEventTime(item.eventTime());

            AuditQueryLog entry = new AuditQueryLog();
            entry.setEventTime(eventTime);
            entry.setExpireAt(AuditRetention.queryLogExpireAt(eventTime));
            entry.setUserId(user.userId());
            entry.setUserName(user.name());
            entry.setDeptName(user.deptName());
            entry.setDsId(ds.getId());
            entry.setDsName(ds.getDsName());
            entry.setDbType(ds.getDbType());
            entry.setTableName(item.tableName());
            entry.setSqlText(item.sqlText());
            entry.setDurationMs(item.durationMs());
            entry.setRowCount(item.rowCount());
            entry.setScanRows(item.scanRows());
            entry.setIsSlow(Boolean.TRUE.equals(item.isSlow()));
            entry.setIsTimeout(Boolean.TRUE.equals(item.isTimeout()));
            entry.setErrorMsg(item.errorMsg());
            entry.setSource(AuditSource.CLIENT);
            entry.setClientVersion(item.clientVersion() == null ? user.clientVersion() : item.clientVersion());
            entry.setIp(ip);
            entry.setClientBatchId(req.clientBatchId());
            queryLogMapper.insert(entry);
        }
        return new BatchReportResult(size, 0);
    }

    /**
     * 查询授权闸门：具体表行优先于 {@code *} 行（与 S2 匹配规则一致）。
     *
     * <p>批量场景不传表名，退化为「该库是否有任一行授权」。
     */
    private void requireQueryGrant(Long userId, Long dsId, String tableName) {
        List<SysUserDsGrant> grants = grantMapper.selectByUserAndDs(userId, dsId);
        SysUserDsGrant specific = null;
        SysUserDsGrant wildcard = null;
        for (SysUserDsGrant g : grants) {
            if (g.getTableName() == null) {
                continue;
            }
            if ("*".equals(g.getTableName())) {
                wildcard = g;
            } else if (tableName != null && tableName.equalsIgnoreCase(g.getTableName())) {
                specific = g;
            }
        }
        SysUserDsGrant effective = specific != null ? specific : wildcard;
        boolean allowed = effective != null
                && (Boolean.TRUE.equals(effective.getCanQuery()) || Boolean.TRUE.equals(effective.getCanSubmit()));
        if (!allowed) {
            throw new BizException(ErrorCode.DATASOURCE_DENIED,
                    "批内含未授权的数据源（dsId=" + dsId + "），整批拒收");
        }
    }

    private LocalDateTime parseEventTime(String text) {
        if (text == null || text.isBlank()) {
            throw new BizException(ErrorCode.INVALID_PARAM, "eventTime 不能为空");
        }
        try {
            return LocalDateTime.parse(text.trim().replace('T', ' '), INPUT);
        } catch (DateTimeParseException e) {
            throw new BizException(ErrorCode.INVALID_PARAM, "eventTime 格式应为 yyyy-MM-dd HH:mm:ss：" + text);
        }
    }
}
