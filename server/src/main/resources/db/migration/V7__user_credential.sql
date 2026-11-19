-- =============================================================================
-- InfoCenter · V7 · 用户凭据（BCrypt 口令）
--
-- 背景：旧系统共享表 `sys_user.password` 存在**明文**存储（测试库全表为 6 位明文），
-- 本项目不能接受明文校验，也不能直接改共享表的 password 列
-- （该列仍被源系统与其他系统使用，改成 BCrypt 会让它们全部登不上）。
--
-- 方案：新建本系统独占的凭据表，只存 BCrypt 哈希。
--   · 登录只比对本表 —— 全程不出现明文比较；
--   · 共享表 `sys_user.password` **只读一次**，由一次性迁移把口令转成 BCrypt 写入本表，
--     之后永不再读；
--   · 改密码仍属源系统职责，本表由迁移/管理台重置同步更新。
-- =============================================================================

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `sys_user_credential` (
  `user_id`       BIGINT UNSIGNED NOT NULL                  COMMENT '→ sys_user.id（一用户一条）',
  `password_hash` VARCHAR(100)    NOT NULL                  COMMENT 'BCrypt 哈希（$2a$/$2b$/$2y$ + cost + 53 位，共 60 字符）',
  `algo`          VARCHAR(16)     NOT NULL DEFAULT 'BCRYPT' COMMENT '算法标识，保留扩展位',
  `source`        VARCHAR(24)     NOT NULL DEFAULT 'MIGRATED'
                                                            COMMENT 'MIGRATED=旧表一次性迁移 / ADMIN_RESET=管理台重置 / SELF=用户自设',
  `created_at`    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_at`    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`),
  KEY `idx_source` (`source`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户凭据（仅存 BCrypt 哈希，绝不明文）';

SET FOREIGN_KEY_CHECKS = 1;
