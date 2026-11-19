package cn.infocenter.mapper;

import cn.infocenter.domain.entity.AuditQueryBatch;
import org.apache.ibatis.annotations.Param;

/**
 * {@code audit_query_batch} 数据访问 —— 批量补报的幂等键。
 *
 * <p><b>append-only</b>：本表只 INSERT 与 SELECT，没有 UPDATE / DELETE。
 */
public interface AuditQueryBatchMapper {

    /**
     * 记录一次批量补报。
     *
     * <p>依赖唯一键 {@code uk_user_batch (user_id, client_batch_id)}：
     * 重复上报会抛 {@code DuplicateKeyException}，由调用方翻译成「重复」语义。
     *
     * @return 受影响行数
     */
    int insert(AuditQueryBatch batch);

    /**
     * 判断该用户是否已上报过该批次。
     *
     * <p>用于「先查后插」的快速路径；真正防并发靠唯一键。
     */
    int countByUserAndBatch(@Param("userId") Long userId,
                            @Param("clientBatchId") String clientBatchId);
}
