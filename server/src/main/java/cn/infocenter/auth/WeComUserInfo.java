package cn.infocenter.auth;

/**
 * 企微用户资料（服务端从企微接口取回的用户主体）。
 *
 * @param wecomUserid 企微 UserID，登录匹配键
 * @param name        姓名
 * @param deptId      部门 ID（纯属性，不参与权限计算）
 * @param deptName    部门名称（纯属性，不参与权限计算）
 * @param email       邮箱
 * @param mobile      手机号（PII）
 * @param avatarUrl   头像
 */
public record WeComUserInfo(
        String wecomUserid,
        String name,
        String deptId,
        String deptName,
        String email,
        String mobile,
        String avatarUrl) {
}
