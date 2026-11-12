package cn.infocenter.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 客户端版本比较（版本强控的基础）。
 */
class ClientVersionTest {

    @Test
    @DisplayName("同版本视为通过")
    void sameVersionPasses() {
        assertFalse(ClientVersion.isLowerThan("1.0.0", "1.0.0"));
        assertFalse(ClientVersion.isLowerThan("1.0", "1.0.0"));
        assertFalse(ClientVersion.isLowerThan("1.0.0", "1.0"));
    }

    @Test
    @DisplayName("低版本被拒")
    void lowerVersionRejected() {
        assertTrue(ClientVersion.isLowerThan("0.9.9", "1.0.0"));
        assertTrue(ClientVersion.isLowerThan("1.0.0", "1.0.1"));
        assertTrue(ClientVersion.isLowerThan("1.0.0", "1.1.0"));
        assertTrue(ClientVersion.isLowerThan("0.9.0", "1.0.0"));
    }

    @Test
    @DisplayName("高版本通过")
    void higherVersionPasses() {
        assertFalse(ClientVersion.isLowerThan("1.0.1", "1.0.0"));
        assertFalse(ClientVersion.isLowerThan("1.1.0", "1.0.0"));
        assertFalse(ClientVersion.isLowerThan("2.0.0", "1.0.0"));
    }

    @Test
    @DisplayName("版本号缺失或非法时 fail-safe 判为过低")
    void missingVersionFailsSafe() {
        assertTrue(ClientVersion.isLowerThan(null, "1.0.0"));
        assertTrue(ClientVersion.isLowerThan("", "1.0.0"));
        assertTrue(ClientVersion.isLowerThan("   ", "1.0.0"));
        assertTrue(ClientVersion.isLowerThan("abc", "1.0.0"));
    }

    @Test
    @DisplayName("预发布后缀被忽略")
    void preReleaseSuffixIgnored() {
        assertFalse(ClientVersion.isLowerThan("1.0.0-beta.1", "1.0.0"));
    }
}
