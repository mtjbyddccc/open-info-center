package cn.infocenter;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * InfoCenter 平台服务端入口。
 *
 * <p>设计约束（见 doc/db_design/README.md）：
 * <ul>
 *   <li>模型 B：所有 SQL（含 SELECT）都经服务端执行，客户端零直连凭证；</li>
 *   <li>判定内核在服务端<b>重做解析</b>，不信任客户端结论；</li>
 *   <li>审计表 append-only，平台账号仅 INSERT/SELECT。</li>
 * </ul>
 */
@SpringBootApplication
@MapperScan("cn.infocenter.mapper")
// 扫描整个 cn.infocenter 而不只是 config：ExcelImportProperties 在 excelimport 包下，
// 原来只扫 config 会漏注册 → 启动直接 UnsatisfiedDependency 失败
@ConfigurationPropertiesScan("cn.infocenter")
@EnableScheduling
public class InfoCenterApplication {

    public static void main(String[] args) {
        SpringApplication.run(InfoCenterApplication.class, args);
    }
}
