package cn.infocenter.mapper;

import cn.infocenter.domain.entity.MetricOmSyncLog;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code metric_om_sync_log} 数据访问 —— OM 同步留痕（V25 建表，第 4 期启用）。
 *
 * <p>SQL 全部写在 {@code resources/mapper/MetricOmSyncLogMapper.xml}。
 */
public interface MetricOmSyncLogMapper {

    /** 某变体的留痕（倒序，分页） */
    java.util.List<MetricOmSyncLog> selectPageByVariant(@Param("variantId") Long variantId,
                                                        @Param("offset") int offset,
                                                        @Param("size") int size);

    /** 新增留痕 */
    int insert(MetricOmSyncLog row);
}
