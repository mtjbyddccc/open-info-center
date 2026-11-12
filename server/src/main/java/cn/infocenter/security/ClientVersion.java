package cn.infocenter.security;

/**
 * 客户端版本号比较（语义化版本的数字段比较）。
 *
 * <p>只比较 {@code 主.次.修订} 三段数字；预发布后缀（{@code -beta.1}）被忽略，
 * 即 {@code 1.0.0-beta} 与 {@code 1.0.0} 视为同版本 —— 阶段 1 不需要区分预发布。
 */
public final class ClientVersion {

    private ClientVersion() {
    }

    /**
     * 比较两个版本号。
     *
     * @return a &lt; b 返回负数，相等返回 0，a &gt; b 返回正数
     */
    public static int compare(String a, String b) {
        int[] va = parse(a);
        int[] vb = parse(b);
        for (int i = 0; i < 3; i++) {
            if (va[i] != vb[i]) {
                return Integer.compare(va[i], vb[i]);
            }
        }
        return 0;
    }

    /**
     * 当前版本是否低于最低要求版本。
     *
     * <p>版本号缺失或格式非法时<b>按不通过处理</b>（fail-safe）——
     * 宁可拦住一个版本号写错的客户端，也不能放行一个版本过低的客户端。
     */
    public static boolean isLowerThan(String current, String minRequired) {
        if (current == null || current.isBlank()) {
            return true;
        }
        return compare(current, minRequired) < 0;
    }

    private static int[] parse(String version) {
        int[] out = new int[]{0, 0, 0};
        if (version == null) {
            return out;
        }
        String[] parts = version.trim().split("[.\\-+]");
        for (int i = 0; i < 3 && i < parts.length; i++) {
            try {
                out[i] = Integer.parseInt(parts[i].trim());
            } catch (NumberFormatException ignored) {
                // 非数字段按 0 处理；配合 isLowerThan 的 fail-safe 一起构成防线
            }
        }
        return out;
    }
}
