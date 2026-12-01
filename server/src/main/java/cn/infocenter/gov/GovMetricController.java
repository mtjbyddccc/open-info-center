package cn.infocenter.gov;

import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.common.api.PageResult;
import cn.infocenter.domain.entity.GovMetric;
import cn.infocenter.security.ClientPerms;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import cn.infocenter.security.RequiresPerm;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 指标口径台账（需求 11 · 口径审计，V15）。
 *
 * <p>权限点 {@code governance}（V14 已注册）：口径台账的增删改 + OM 推送管理。
 * 台账是单一可信源；增删改同事务留审计，事务提交后异步推 OM，
 * 前端「同步状态」列展示 未同步/上传中/已同步/失败。
 *
 * <p>契约见 {@code doc/db_design/08-运维审计与口径审计域.md} §2.4。
 */
@RestController
@RequestMapping("/api/v1/gov/metrics")
@RequiresPerm(ClientPerms.GOVERNANCE)
public class GovMetricController {

    private final GovMetricService service;

    public GovMetricController(GovMetricService service) {
        this.service = service;
    }

    /** 分页检索（domain/owner/status/keyword 过滤，含同步状态列） */
    @GetMapping
    public ApiResponse<PageResult<GovMetric>> list(
            @RequestParam(required = false) String domain,
            @RequestParam(required = false) String owner,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(service.list(domain, owner, status, keyword, page, size));
    }

    /** 详情 */
    @GetMapping("/{id}")
    public ApiResponse<GovMetric> detail(@PathVariable Long id) {
        return ApiResponse.ok(service.detail(id));
    }

    /** 新增（同事务留审计；提交后异步推 OM） */
    @PostMapping
    public ApiResponse<GovMetric> create(@RequestBody GovMetric req) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(service.create(me, req));
    }

    /** 修改（字段级审计；重新推 OM 覆盖同实体） */
    @PutMapping("/{id}")
    public ApiResponse<GovMetric> update(@PathVariable Long id, @RequestBody GovMetric req) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(service.update(me, id, req));
    }

    /** 删除（台账硬删 + 异步删 OM；审计留痕） */
    @DeleteMapping("/{id}")
    public ApiResponse<Map<String, Object>> delete(@PathVariable Long id) {
        LoginUser me = CurrentUserHolder.require();
        return ApiResponse.ok(service.delete(me, id));
    }

    /** 手动重推 OM（synced_to_om=3 失败态时前端「重试」按钮） */
    @PostMapping("/{id}/resync")
    public ApiResponse<Void> resync(@PathVariable Long id) {
        LoginUser me = CurrentUserHolder.require();
        service.resync(me, id);
        return ApiResponse.ok(null);
    }
}
