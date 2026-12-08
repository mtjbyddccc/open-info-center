package cn.infocenter.mapper;

import cn.infocenter.domain.entity.GovCalcParam;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 计算参数台账数据访问（V22）。与 {@link GovMetricMapper} 同构。
 */
public interface GovCalcParamMapper {

    GovCalcParam selectById(@Param("id") Long id);

    /** 参数名查重（UK） */
    GovCalcParam selectByName(@Param("paramName") String paramName);

    int insert(GovCalcParam row);

    int update(GovCalcParam row);

    int deleteById(@Param("id") Long id);

    List<GovCalcParam> selectPage(@Param("owner") String owner,
                                  @Param("executor") String executor,
                                  @Param("keyword") String keyword,
                                  @Param("offset") int offset,
                                  @Param("size") int size);

    long countPage(@Param("owner") String owner,
                   @Param("executor") String executor,
                   @Param("keyword") String keyword);
}
