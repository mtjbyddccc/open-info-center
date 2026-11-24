package cn.infocenter.domain.enums;

/**
 * 表级安全分级（{@code sec_table_level.security_level}）—— 数据敏感度维度。
 *
 * <p><b>与库级 {@link DsTier} 是两套独立体系</b>：tier 表达库的运维风险
 * （L1 开发测试 / L2 一般业务 / L3 核心生产，数字越大越敏感），本枚举表达表的数据敏感度
 * （公开 / 内部 / 秘密 / 机密，依据《数据安全项目分级机制》）。
 * 两者不可互换代指，判定时按「表级就高提升」叠加。
 *
 * <p>判定语义（详见 {@code doc/db_design/03-审批策略域.md}）：
 * <ul>
 *   <li>L1 公开级：无附加限制；</li>
 *   <li>L2 内部级：本中心（center_name 比对）按库现状；跨中心查询/导出被拦截引导提工单；</li>
 *   <li>L3 秘密级：变更 ≥1 名本库审核人（不强制 Owner）；查询/导出同样拦截；</li>
 *   <li>L4 机密级：变更 ≥2 人会签且必含 Owner；查询/导出同样拦截。</li>
 * </ul>
 */
public enum SecurityLevel {

    /** 公开级：可公开获取或已主动公开，泄露不会造成损害 */
    L1("公开级"),
    /** 内部级：仅限内部使用，泄露造成轻微影响或管理不便 */
    L2("内部级"),
    /** 秘密级：泄露会损害竞争优势、造成经济损失或侵害个人权益 */
    L3("秘密级"),
    /** 机密级：泄露会严重损害核心利益、危及经营安全或引发重大合规风险 */
    L4("机密级");

    private final String desc;

    SecurityLevel(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }

    /** 等级序（用于就高比较），L1 最低 L4 最高 */
    public int rank() {
        return ordinal() + 1;
    }

    /** 解析字面值，非法值返回 null（调用方按「未命中」处理） */
    public static SecurityLevel of(String text) {
        if (text == null) {
            return null;
        }
        try {
            return valueOf(text.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
