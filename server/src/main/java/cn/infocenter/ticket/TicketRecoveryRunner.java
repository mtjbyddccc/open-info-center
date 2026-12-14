package cn.infocenter.ticket;

import cn.infocenter.audit.AuditService;
import cn.infocenter.domain.entity.Ticket;
import cn.infocenter.domain.enums.AuditBizType;
import cn.infocenter.domain.enums.OperatorRole;
import cn.infocenter.domain.enums.TicketStatus;
import cn.infocenter.mapper.TicketMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 卡死工单恢复器 —— 把上次进程异常退出时遗留的 {@code EXECUTING} 工单收尾为 {@code FAILED}。
 *
 * <p><b>为什么必须有它</b>：工单执行是三段式（置 EXECUTING → 连目标库执行 → 落终态），
 * 任意一段被硬中断（JVM 崩溃、发布重启、落终态语句报错）都会让工单<b>永久卡在 EXECUTING</b>：
 * <ul>
 *   <li>{@code cancel} 只允许 PENDING / APPROVED；</li>
 *   <li>{@code resubmit} 只允许 FAILED；</li>
 *   <li>{@code execute} 只允许 APPROVED。</li>
 * </ul>
 * 三条出路全被状态守卫堵死，工单变成无法操作、也无法清理的死数据。
 *
 * <p>收尾为 FAILED 后提交人可点「重新提审」自救 —— 会签重置、{@code exec_batch_no} 保留累计，
 * 与正常失败路径完全一致，不需要为恢复逻辑单开状态机分支。
 *
 * <p><b>为什么在启动时做，而不是定时任务</b>：执行线程与 Web 请求共用同一 JVM，
 * 进程退出就意味着执行线程已死，残留的 EXECUTING 必然是中断残留，不存在「仍在执行」的误判。
 * 定时任务反而会引入「运行中误杀长事务」的风险。
 *
 * <p><b>为什么不用 {@code @Transactional}</b>：这里刻意「先改数据、再补审计」而不是相反 ——
 * 数据恢复是硬需求（否则工单永久死亡），审计补写失败只记 warn，不能让整批回滚。
 */
@Component
public class TicketRecoveryRunner {

    private static final Logger log = LoggerFactory.getLogger(TicketRecoveryRunner.class);

    /** 写入 {@code error_msg} 的中断说明：必须让提交人看懂「不是我改坏的，是服务中断，重提即可」 */
    private static final String RECOVER_MSG =
            "执行过程被服务中断（重启或异常退出），本次执行结果未知；请确认目标库数据后点「重新提审」";

    private final TicketMapper ticketMapper;
    private final AuditService auditService;
    private final cn.infocenter.mapper.TicketImportProgressMapper importProgressMapper;

    public TicketRecoveryRunner(TicketMapper ticketMapper, AuditService auditService,
                                cn.infocenter.mapper.TicketImportProgressMapper importProgressMapper) {
        this.ticketMapper = ticketMapper;
        this.auditService = auditService;
        this.importProgressMapper = importProgressMapper;
    }

    /**
     * 应用就绪后执行一次恢复。
     *
     * <p>用 {@link ApplicationReadyEvent} 而非 {@code @PostConstruct}：
     * 此时 Flyway 迁移已完成、Mapper 完全可用、Web 端口已就绪，不会在上下文半初始化状态下动数据。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStartup() {
        try {
            // 先查出来用于补审计：必须是「已被卡住」的那批，不能事后按状态反查（已被改掉）
            List<Ticket> stuck = ticketMapper.selectPageFiltered(
                    null, List.of(TicketStatus.EXECUTING), null, "CHANGE", 0, 200);

            int changed = ticketMapper.recoverStuckExecuting(RECOVER_MSG);
            if (changed <= 0) {
                return;
            }
            log.warn("发现 {} 条工单卡在 EXECUTING（上次进程异常退出遗留），已统一收尾为 FAILED", changed);

            // Excel 导入（V24）：残留的执行中进度行同步置 INTERRUPTED（与工单 FAILED 对齐）
            try {
                int ip = importProgressMapper.markInterrupted(
                        "服务中断（重启或异常退出），导入结果未知；请确认目标库数据后重试");
                if (ip > 0) {
                    log.warn("发现 {} 条 Excel 导入进度行残留执行中，已置 INTERRUPTED", changed);
                }
            } catch (Exception e) {
                log.warn("Excel 导入进度恢复失败（不影响工单恢复）：{}", e.getMessage());
            }

            for (Ticket t : stuck) {
                try {
                    auditService.recordTicket(t, "EXEC_FAIL",
                            TicketStatus.EXECUTING, TicketStatus.FAILED,
                            null, null, null, OperatorRole.SYSTEM,
                            "服务启动恢复：上次执行被中断，已收尾为失败，可由提交人重新提审");
                } catch (Exception e) {
                    // 审计补写失败不影响数据恢复，只记日志
                    log.warn("卡死工单 {} 恢复审计写入失败：{}", t.getTicketNo(), e.getMessage());
                }
            }
        } catch (Exception e) {
            // 恢复失败不能让应用起不来：业务功能仍可用，只是历史脏数据暂存
            log.error("卡死工单恢复失败（应用继续启动）", e);
        }
    }
}
