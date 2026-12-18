package cn.infocenter.mapper;

import cn.infocenter.domain.entity.MetricMaster;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * {@code metric_master} 数据访问 —— 指标主表（V25）。
 *
 * <p>SQL 全部写在 {@code resources/mapper/MetricMasterMapper.xml}（显式 SQL，可审计）。
 */
public interface MetricMasterMapper {

    /** 按主键查（含软删行，软删过滤由调用方决定） */
    MetricMaster selectById(@Param("id") Long id);

    /** 按指标名查（唯一键冲突校验；含软删行防 name 复用） */
    MetricMaster selectByName(@Param("metricName") String metricName);

    /** 新增 */
    int insert(MetricMaster row);

    /** 更新非版本触发字段（白名单：business_abbr/owner/scene/analysis_dims/updated_by；
     *  metric_name/metric_type/domain 禁改——domain 升版走版本链路） */
    int update(MetricMaster row);

    /** 域回写（发布钩子专用：version.domain 固化时回写 master.domain，改域不级联） */
    int updateDomain(@Param("domain") String domain, @Param("id") Long id);

    /** 软删标记（删除指标会签通过钩子用：deleted=1，列表/详情/依赖候选即不可见） */
    int markDeleted(@Param("id") Long id,
                    @Param("deleted") Integer deleted,
                    @Param("updatedBy") Long updatedBy);

    /** 分页检索（keyword 模糊名称/英文名/缩写 + metricType/domain/owner 过滤） */
    List<MetricMaster> selectPage(@Param("metricType") String metricType,
                                  @Param("domain") String domain,
                                  @Param("owner") String owner,
                                  @Param("keyword") String keyword,
                                  @Param("offset") int offset,
                                  @Param("size") int size);

    long countPage(@Param("metricType") String metricType,
                   @Param("domain") String domain,
                   @Param("owner") String owner,
                   @Param("keyword") String keyword);

    /** 全部在用指标（血缘递归遍历用，一期指标量级 < 百，内存遍历） */
    List<MetricMaster> selectAllActive();
}
