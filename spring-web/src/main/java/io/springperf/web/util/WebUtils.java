package io.springperf.web.util;

public class WebUtils {

    /**
     * 拼接两个 URL 路径，确保结果以 / 开头，不以 / 结尾。
     * 例如：
     * join("/api/", "/user/") =&gt; "/api/user"
     * join("api", "user") =&gt; "/api/user"
     * join(null, "test/") =&gt; "/test"
     * join("/api", null) =&gt; "/api"
     */
    public static String pathJoin(String part1, String part2) {
        // 1. 安全处理 null 或空白
        String p1 = normalize(part1);
        String p2 = normalize(part2);

        if (p1.isEmpty() && p2.isEmpty()) {
            return "/";
        }

        // 2. 去除前后多余的斜杠（中间再拼接时不会出现重复斜杠）
        if (!p1.isEmpty() && !p2.isEmpty()) {
            return formatPath(p1) + formatPath(p2);
        } else if (!p1.isEmpty()) {
            return formatPath(p1);
        } else {
            return formatPath(p2);
        }
    }

    /**
     * 规范化输入字符串：去掉首尾空格，防止 null。
     */
    public static String normalize(String part) {
        return part == null ? "" : part.trim();
    }

    /**
     * 去掉字符串尾部的斜杠并保证首部一定有斜杠。
     */
    public static String formatPath(String path) {
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        if (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return path;
    }

    /**
     * 去掉 fragment（'#' 及其后）后的 URL。
     * <p>
     * fragment 不会发给服务器，任何按 path / query 解析 Location 的代码都必须先截掉它： {@code /target#sec?x=1} 里的 {@code ?x=1} 属于 fragment，不是
     * query（RFC 3986 §3.5）。
     * </p>
     */
    public static String stripFragment(String url) {
        if (url == null) {
            return "";
        }
        int hash = url.indexOf('#');
        return hash >= 0 ? url.substring(0, hash) : url;
    }

    /**
     * URL 的 fragment 段（含前导 '#'）；没有 fragment 时返回空串。 返回值可直接拼接到 {@link #stripFragment} 之后还原原串。
     */
    public static String fragmentPart(String url) {
        if (url == null) {
            return "";
        }
        int hash = url.indexOf('#');
        return hash >= 0 ? url.substring(hash) : "";
    }

    /**
     * URL 的 query 段（含前导 '?'），**只取 fragment 之前的部分**；没有 query 时返回空串。
     * <p>
     * 先截 fragment 再找 '?' 是这里的核心：反过来先找 '?' 会把 fragment 里的问号当成 query 起点。
     * </p>
     */
    public static String queryPart(String url) {
        String beforeFragment = stripFragment(url);
        int q = beforeFragment.indexOf('?');
        return q >= 0 ? beforeFragment.substring(q) : "";
    }

    /**
     * URL 的 path 段（fragment 与 query 之前）。{@code /a/b?x=1#f} 返回 {@code /a/b}。
     */
    public static String pathPart(String url) {
        String beforeFragment = stripFragment(url);
        int q = beforeFragment.indexOf('?');
        return q >= 0 ? beforeFragment.substring(0, q) : beforeFragment;
    }

    /**
     * 返回字符串中所有 '/' 的位置下标。
     *
     * @param url 输入字符串，可为 null
     * @return 所有 '/' 的索引坐标数组，如果没有则返回长度为 0 的数组
     */
    public static int[] findAllSlashIndices(String url) {
        if (url == null || url.isEmpty()) {
            return new int[0];
        }

        final int len = url.length();
        // 预分配最大可能结果，避免动态扩容
        int[] temp = new int[len];
        int count = 0;

        for (int i = 0; i < len; i++) {
            if (url.charAt(i) == '/') {
                temp[count++] = i;
            }
        }

        if (count == 0) {
            return new int[0];
        }

        // 拷贝为紧凑数组
        int[] result = new int[count];
        System.arraycopy(temp, 0, result, 0, count);
        return result;
    }
}
