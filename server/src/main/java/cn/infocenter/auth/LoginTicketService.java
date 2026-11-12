package cn.infocenter.auth;

import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.config.AuthProperties;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 一次性登录票据（loginTicket）服务。
 *
 * <p>用途：企微回调发生在<b>浏览器</b>里，而最终要发令牌的是<b>客户端进程</b>。
 * 中间的凭据传递靠这张短命票据：
 * <pre>
 * 浏览器 ──企微 302──► 服务端 /auth/wecom/callback
 *                          ├─ 用 code 换 userid、查库建档
 *                          ├─ 生成 loginTicket（60 秒，一次性）
 *                          └─ 302 ──► infocenter://login?ticket=xxx
 *                                              │
 * 客户端进程 ────────────────────────────────┘
 *     └─ POST /auth/exchange { ticket } ──► 消费票据 ──► 拿到 JWT
 * </pre>
 *
 * <p><b>一次性</b>：{@link ConcurrentHashMap#remove} 是原子操作，票据被取出即从存储中消失，
 * 重复兑换必然失败。
 *
 * <p><b>不落库</b>：票据 60 秒内有效、只在本进程内使用，落库没有收益。
 * 多实例部署时需要换成共享存储（Redis），否则回调落到 A 实例、兑换落到 B 实例会失败 ——
 * 当前部署形态是单实例，此限制记录在此。
 */
@Service
public class LoginTicketService {

    /** 票据条目 */
    private record TicketEntry(Long userId, String wecomUserid, long expireAtMillis) {
    }

    private final Map<String, TicketEntry> tickets = new ConcurrentHashMap<>();
    private final AuthProperties props;

    public LoginTicketService(AuthProperties props) {
        this.props = props;
    }

    /**
     * 签发一次性票据。
     *
     * @param userId      用户 ID
     * @param wecomUserid 企微 UserID
     * @return 票据串（客户端凭此换发令牌）
     */
    public String issue(Long userId, String wecomUserid) {
        purgeExpired();
        String ticket = UUID.randomUUID().toString().replace("-", "");
        long ttlMillis = props.getLoginTicketTtlSeconds() * 1000L;
        tickets.put(ticket, new TicketEntry(userId, wecomUserid, System.currentTimeMillis() + ttlMillis));
        return ticket;
    }

    /**
     * 消费票据（一次性）。
     *
     * @param ticket 票据串
     * @return 票据对应的用户 ID
     * @throws BizException 票据不存在 / 已被使用 / 已过期
     */
    public Long consume(String ticket) {
        if (ticket == null || ticket.isBlank()) {
            throw new BizException(ErrorCode.TOKEN_INVALID, "缺少登录票据");
        }
        TicketEntry entry = tickets.remove(ticket);
        if (entry == null) {
            throw new BizException(ErrorCode.TOKEN_INVALID, "登录票据无效或已被使用，请重新扫码登录");
        }
        if (entry.expireAtMillis() < System.currentTimeMillis()) {
            throw new BizException(ErrorCode.TOKEN_INVALID, "登录票据已过期，请重新扫码登录");
        }
        return entry.userId();
    }

    /** 清理过期票据（签发时顺带做，避免定时任务） */
    private void purgeExpired() {
        long now = System.currentTimeMillis();
        tickets.entrySet().removeIf(e -> e.getValue().expireAtMillis() < now);
    }
}
