package cn.infocenter.ticket.assess;

import cn.infocenter.domain.entity.SecTableLevel;
import cn.infocenter.domain.enums.SecurityLevel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 表级安全分级判定单元测试（V12）：中心分流 / 审批提升 / 等级解析。
 */
class SecLevelRuleTest {

    private static SecTableLevel row(String level, String center) {
        SecTableLevel r = new SecTableLevel();
        r.setStatus("ACTIVE");
        r.setSecurityLevel(SecurityLevel.of(level));
        r.setCenterName(center);
        return r;
    }

    @Test
    void 本中心_L1L2_不提升() {
        assertNull(SecLevelRule.judgeChangeUpgrade(row("L1", "信息管理中心"), true));
        // 本中心成员 L2 不提升（按库 tier 现状）
        assertNull(SecLevelRule.judgeChangeUpgrade(row("L2", "信息管理中心"), true));
    }

    @Test
    void 本中心_L3_提升1人不强制Owner() {
        SecLevelRule.Upgrade up = SecLevelRule.judgeChangeUpgrade(row("L3", "信息管理中心"), true);
        assertTrue(up != null && up.minApprovers() == 1 && !up.requireOwner());
    }

    @Test
    void 本中心_L4_提升2人含Owner() {
        SecLevelRule.Upgrade up = SecLevelRule.judgeChangeUpgrade(row("L4", "信息管理中心"), true);
        assertTrue(up != null && up.minApprovers() == 2 && up.requireOwner());
    }

    @Test
    void 跨中心_L2_视同L3提升() {
        SecLevelRule.Upgrade up = SecLevelRule.judgeChangeUpgrade(row("L2", "信息管理中心"), false);
        assertTrue(up != null && up.minApprovers() == 1 && !up.requireOwner());
    }

    @Test
    void 跨中心_L1_不提升() {
        assertNull(SecLevelRule.judgeChangeUpgrade(row("L1", "信息管理中心"), false));
    }

    @Test
    void 跨中心_L4_提升2人含Owner() {
        SecLevelRule.Upgrade up = SecLevelRule.judgeChangeUpgrade(row("L4", "信息管理中心"), false);
        assertTrue(up != null && up.minApprovers() == 2 && up.requireOwner());
    }

    @Test
    void 停用行_不提升() {
        SecTableLevel disabled = row("L4", "信息管理中心");
        disabled.setStatus("DISABLED");
        assertNull(SecLevelRule.judgeChangeUpgrade(disabled, true));
    }

    @Test
    void 中心分流_同中心为内部() {
        assertTrue(SecLevelRule.isInternalUser(row("L3", "信息管理中心"), "信息管理中心"));
        assertTrue(SecLevelRule.isInternalUser(row("L3", "信息管理中心"), "信息管理中心 "));
        // 用户未填 + 记录未填 → 视为同中心（清单未维护时不全员拦截）
        assertTrue(SecLevelRule.isInternalUser(row("L3", null), null));
        // 用户未填 + 记录已填 → 非本中心
        assertTrue(!SecLevelRule.isInternalUser(row("L3", "信息管理中心"), null));
        // 不同中心
        assertTrue(!SecLevelRule.isInternalUser(row("L3", "信息管理中心"), "产品事业部"));
        // 记录未填 → 按默认中心判定
        assertTrue(!SecLevelRule.isInternalUser(row("L3", null), "产品事业部"));
        assertTrue(SecLevelRule.isInternalUser(row("L3", null), "信息管理中心"));
    }

    @Test
    void 等级解析_非法值返回null() {
        assertNull(SecurityLevel.of(null));
        assertNull(SecurityLevel.of("X1"));
        assertTrue(SecurityLevel.of("l3") == SecurityLevel.L3);
        assertEquals(1, SecurityLevel.L1.rank());
        assertEquals(4, SecurityLevel.L4.rank());
    }
}
