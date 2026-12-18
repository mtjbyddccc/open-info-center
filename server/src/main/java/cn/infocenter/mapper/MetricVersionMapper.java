package cn.infocenter.mapper;

import cn.infocenter.domain.entity.MetricVersion;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code metric_version} 数据访问 —— 指标版本（V25）。
 *
 * <p>SQL 全部写在 {@code resources/mapper/MetricVersionMapper.xml}。
 */
public interface MetricVersionMapper {

    /** 按主键查 */
    MetricVersion selectById(@Param("id") Long id);

    /** 按 (变体, 版本号) 查 */
    MetricVersion selectByVariantAndVersion(@Param("variantId") Long variantId, @Param("version") int version);

    /** 某变体的版本历史（version 倒序） */
    List<MetricVersion> selectByVariantId(@Param("variantId") Long variantId);

    /** 变体内当前最大版本号（复制新草稿 version+1 用） */
    Integer selectMaxVersion(@Param("variantId") Long variantId);

    /** 新增 */
    int insert(MetricVersion row);

    /** 编辑草稿（快照区 + 读当前值三列 + domain 草稿位；仅 draft 由服务层守卫） */
    int updateDraft(MetricVersion row);

    /** 发布（draft → published + published_at/by） */
    int publish(@Param("id") Long id,
                @Param("publishedBy") Long publishedBy,
                @Param("cascadeType") String cascadeType);

    /** 置 status（回拨/状态兜底用） */
    int updateStatus(@Param("id") Long id, @Param("status") String status);

    /** OM 推送成功后回写本版本 omSynced=1（历史事实：指针前移不回置，MetricOmSyncService 用） */
    int markOmSynced(@Param("id") Long id, @Param("omSynced") Integer omSynced);
}
