package cn.infocenter.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.FileCopyUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * OpenAPI 文档装配。
 *
 * <p>文档来源 = 代码扫描（Phase 1 已实现控制器）+ 静态契约合并（Phase 2 五域，
 * {@code openapi/phase2-contract.yaml}），使 Swagger UI 与接口血缘工具在
 * Phase 2 实现前就能看到<b>全部 36 个接口</b>。
 *
 * <p>维护约定：Phase 2 各接口实现后，以代码注解（{@code @Operation} 等）为准，
 * 同步删除 {@code phase2-contract.yaml} 中对应条目，避免双份漂移。
 */
@Configuration
public class OpenApiConfig {

    /** 静态契约文件（classpath），启动时解析并合并进 /v3/api-docs */
    private static final String PHASE2_CONTRACT = "openapi/phase2-contract.yaml";

    @Bean
    public OpenAPI infocenterOpenApi() {
        Info info = new Info()
                .title("InfoCenter 平台服务端 API")
                .description("数据库审计平台 · 中心服务端。响应统一包装 {code, msg, data}，code=0 成功。"
                        + "鉴权方式：Swagger UI 右上角 Authorize 填入 /api/v1/auth/login 返回的 accessToken。"
                        + "Phase 2 接口当前为契约先行（未实现），调用返回 404；实现进度见 server/api/。")
                .version("1.0.0-phase1+phase2-contract");

        OpenAPI openApi = new OpenAPI()
                .info(info)
                .components(new Components().addSecuritySchemes("bearerAuth",
                        new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")));

        // 合并 Phase 2 静态契约（解析失败不阻断启动，仅记 warn —— 文档能力不应影响服务）
        OpenAPI staticDoc = parseStaticContract();
        if (staticDoc != null) {
            if (staticDoc.getTags() != null) {
                staticDoc.getTags().forEach(openApi::addTagsItem);
            }
            if (staticDoc.getPaths() != null) {
                staticDoc.getPaths().forEach(openApi::path);
            }
            if (staticDoc.getComponents() != null && staticDoc.getComponents().getSchemas() != null) {
                staticDoc.getComponents().getSchemas().forEach(openApi.getComponents()::addSchemas);
            }
        }
        return openApi;
    }

    /** 解析 classpath 下的 Phase 2 静态契约 YAML */
    private OpenAPI parseStaticContract() {
        try {
            org.springframework.core.io.ClassPathResource resource =
                    new org.springframework.core.io.ClassPathResource(PHASE2_CONTRACT);
            String yaml = FileCopyUtils.copyToString(
                    new java.io.InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8));
            io.swagger.parser.OpenAPIParser parser = new io.swagger.parser.OpenAPIParser();
            io.swagger.v3.parser.core.models.ParseOptions options =
                    new io.swagger.v3.parser.core.models.ParseOptions();
            options.setResolve(true);
            return parser.readContents(yaml, null, options).getOpenAPI();
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(OpenApiConfig.class)
                    .warn("Phase 2 静态契约合并失败（不影响服务启动）：{}", e.getMessage());
            return null;
        }
    }
}
