package cn.infocenter.domain.enums;

/**
 * 角色授予来源。
 *
 * <p>Phase 1 恒为 {@link #MANUAL}（权限跟随人，不跟随部门，D13）。
 * {@link #DEPT} 是为二阶段恢复「部门级授权」预留的取值，届时无需改表。
 */
public enum GrantSource {

    /** 管理员逐人配置 */
    MANUAL("人工配置"),
    /** 部门继承（二阶段预留） */
    DEPT("部门继承");

    private final String desc;

    GrantSource(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }
}
