package cn.infocenter.ticket.assess;

import cn.infocenter.domain.entity.SecTableLevel;
import cn.infocenter.mapper.SecTableLevelMapper;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 表级安全分级判定入口 —— 敏感表（{@code sec_table_level}）与判定链路的粘合层。
 *
 * <p><b>判定口径（数据安全项目分级机制）</b>：
 * <ol>
 *   <li>先查 {@code sec_table_level}（ds_id 精确命中，回退 db_name 台账行）；
 *       未命中 → 按库 tier 现状运作，{@link #find} 返回 null；</li>
 *   <li>命中后按登录人 {@code sys_user.center_name} 分流：
 *       <ul>
 *         <li><b>本中心成员</b>（与分级行 center_name 相同）：查询导出不受限；
 *             变更按表级提升 —— L3 ≥1 审核人（不强制 Owner）、L4 ≥2 人 + 必含 Owner；</li>
 *         <li><b>跨中心成员</b>：L1 放行；L2/L3/L4 查询/导出被拦截引导提工单，
 *             变更按同档审批提升。</li>
 *       </ul></li>
 * </ul>
 *
 * <p><b>缓存</b>：清单量级在百级、变更低频，用短 TTL 缓存扛判定高频查询；
 * 管理台增改时调用 {@link #evict()} 失效（进程内状态，多实例部署靠 TTL 兜底）。
 */
@Component
public class SecLevelRule {

    /** 默认适用中心：分级行未填 center_name 时按此中心判定 */
    public static final String DEFAULT_CENTER = "信息管理中心";

    /** 缓存 TTL：5 分钟（管理台写路径会主动失效，TTL 兜多实例与漏失效场景） */
    private static final long CACHE_TTL_MS = 5 * 60 * 1000L;

    private record CacheEntry(SecTableLevel row, long loadedAt) {
    }

    private final SecTableLevelMapper mapper;

    /** key = dsId|dbName|tableName（恒小写） */
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    public SecLevelRule(SecTableLevelMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 匹配表级分级行（带缓存）。
     *
     * @return 命中的生效行；未配置返回 {@code null}
     */
    public SecTableLevel find(Long dsId, String dbName, String tableName) {
        if (dbName == null || dbName.isBlank()
                || tableName == null || "unknown".equals(tableName)) {
            return null;
        }
        String key = dsId + "|" + dbName.toLowerCase() + "|" + tableName.toLowerCase();
        long now = System.currentTimeMillis();
        var hit = cache.get(key);
        if (hit != null && hit.loadedAt() + CACHE_TTL_MS > now) {
            return hit.row();
        }
        SecTableLevel row = mapper.selectActive(dsId, dbName, tableName);
        cache.put(key, new CacheEntry(row, now));
        return row;
    }

    /** 失效全部缓存（管理台写路径调用） */
    public void evict() {
        cache.clear();
    }

    /**
     * 登录人是否为该分级行的「本中心」成员。
     *
     * <p>记录未填 center_name 时按默认中心处理；用户 center_name 为空视为非本中心
     * —— 除非记录也未填（两个都空视为同中心，避免清单未维护时全员被拦）。
     */
    public static boolean isInternalUser(SecTableLevel row, String userCenterName) {
        String rowCenter = row.getCenterName() == null || row.getCenterName().isBlank()
                ? DEFAULT_CENTER
                : row.getCenterName().trim();
        if (userCenterName == null || userCenterName.isBlank()) {
            return row.getCenterName() == null || row.getCenterName().isBlank();
        }
        return rowCenter.equalsIgnoreCase(userCenterName.trim());
    }

    /**
     * 变更工单审批提升判定。
     *
     * <p>表级就高提升（只升不降）：
     * <ul>
     *   <li>本中心成员：L3 → ≥1 审核人（不强制 Owner）；L4 → ≥2 人 + 必含 Owner；
     *       L1/L2 不提升（按库 tier 现状）；</li>
     *   <li>跨中心成员：L1 不提升；L2 视同 L3（工单必经 ≥1 人）；L3/L4 同上。</li>
     * </ul>
     *
     * @return 提升结果；无需提升返回 {@code null}
     */
    public static Upgrade judgeChangeUpgrade(SecTableLevel row, boolean internal) {
        if (row == null || !row.isActive() || row.getSecurityLevel() == null) {
            return null;
        }
        int rank = row.getSecurityLevel().rank();
        // 跨中心成员 L2 提到 L3 档（≥1 人工单审核）
        int effective = (!internal && rank == 2) ? 3 : rank;
        if (effective < 3) {
            return null;
        }
        boolean l4 = effective >= 4;
        return new Upgrade(l4 ? 2 : 1, l4);
    }

    /** 变更审批提升结果：最小审批人数 + 是否强制 Owner */
    public record Upgrade(int minApprovers, boolean requireOwner) {
    }
}
