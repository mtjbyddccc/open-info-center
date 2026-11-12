package cn.infocenter.domain.enums;

/**
 * 角色类型。
 *
 * <p>{@link #SYSTEM} 为内置角色（{@code is_locked=1}，不可删除，权限点集合固定）；
 * {@link #CUSTOM} 为自定义角色。
 */
public enum RoleType {

    /** 内置角色 */
    SYSTEM("系统角色"),
    /** 自定义角色 */
    CUSTOM("自定义角色");

    private final String desc;

    RoleType(String desc) {
        this.desc = desc;
    }

    public String getDesc() {
        return desc;
    }
}
