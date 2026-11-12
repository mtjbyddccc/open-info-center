package cn.infocenter.auth;

import cn.infocenter.auth.dto.UserProfile;
import cn.infocenter.common.api.ApiResponse;
import cn.infocenter.security.CurrentUserHolder;
import cn.infocenter.security.LoginUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 当前用户档案接口。
 *
 * <p>客户端在登录后调用一次，用于拉取角色、权限点与最低版本要求；
 * 之后权限变更可通过再次调用 {@code /me} 感知。
 */
@RestController
@RequestMapping("/api/v1")
public class MeController {

    private final AuthService authService;

    public MeController(AuthService authService) {
        this.authService = authService;
    }

    /** 当前登录用户档案 */
    @GetMapping("/me")
    public ApiResponse<UserProfile> me() {
        LoginUser user = CurrentUserHolder.require();
        return ApiResponse.ok(authService.loadProfile(user.userId()));
    }
}
