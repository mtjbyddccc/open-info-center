package cn.infocenter.auth.dto;

import java.util.List;

/**
 * 用户档案（对应客户端 {@code CurrentUser}，服务端额外携带角色与权限点）。
 *
 * @param key              企微 UserID（客户端的 {@code key}）
 * @param name             姓名
 * @param dept             部门名称
 * @param roleTxt          角色显示名（多角色时用「、」连接）
 * @param role             最高角色 code（ADMIN &gt; AUDITOR &gt; USER），供客户端单值判断
 * @param roles            全部角色 code 列表（角色可叠加）
 * @param perms            功能权限点短码列表
 * @param minClientVersion 当前平台要求的最低客户端版本
 */
public record UserProfile(
        String key,
        String name,
        String dept,
        String roleTxt,
        String role,
        List<String> roles,
        List<String> perms,
        String minClientVersion) {
}
