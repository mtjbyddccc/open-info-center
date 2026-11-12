package cn.infocenter.auth;

import cn.infocenter.common.error.BizException;
import cn.infocenter.common.error.ErrorCode;
import cn.infocenter.domain.entity.SysUser;
import cn.infocenter.mapper.SysUserMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 本地开发用的企微模拟客户端。
 *
 * <p>仅在 {@code infocenter.auth.dev-login-enabled=true} 时装配（<b>生产环境必须关闭</b>）。
 * 语义：把授权码 {@code code} 直接当作 {@code wecomUserid}，
 * 从平台库里查出对应的用户资料 —— 于是「首次登录建档」「资料同步」等真实逻辑
 * 在本地也能被完整跑到，而不是被 mock 掉。
 */
@Component
@ConditionalOnProperty(name = "infocenter.auth.dev-login-enabled", havingValue = "true")
public class DevWeComClient implements WeComClient {

    private final SysUserMapper sysUserMapper;

    public DevWeComClient(SysUserMapper sysUserMapper) {
        this.sysUserMapper = sysUserMapper;
    }

    @Override
    public boolean isConfigured() {
        return true;
    }

    @Override
    public WeComUserInfo fetchUserByCode(String code) {
        if (code == null || code.isBlank()) {
            throw new BizException(ErrorCode.TOKEN_INVALID, "缺少授权码");
        }
        // dev 模式：code 直接当作登录名（旧表 username 列）匹配用户
        SysUser user = sysUserMapper.selectByUsername(code);
        if (user == null) {
            // 未预建档时不允许登录（准入模型），返回空资料走「账号尚未开通」路径
            return new WeComUserInfo(code, code, null, null, null, null, null);
        }
        return new WeComUserInfo(
                user.getUsername(),
                user.getName(),
                user.getDeptId(),
                user.getDeptName(),
                user.getEmail(),
                user.getMobile(),
                user.getAvatarUrl());
    }
}
