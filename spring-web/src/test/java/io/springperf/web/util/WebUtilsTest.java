package io.springperf.web.util;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class WebUtilsTest {

    // ==================== normalize ====================

    @Test
    void normalize_null_returnsEmpty() {
        assertEquals("", WebUtils.normalize(null));
    }

    @Test
    void normalize_trimmed_returnsSame() {
        assertEquals("hello", WebUtils.normalize("hello"));
    }

    @Test
    void normalize_withSpaces_trims() {
        assertEquals("api", WebUtils.normalize("  api  "));
    }

    @Test
    void normalize_empty_returnsEmpty() {
        assertEquals("", WebUtils.normalize(""));
    }

    // ==================== formatPath ====================

    @Test
    void formatPath_withoutLeadingSlash_addsSlash() {
        assertEquals("/api", WebUtils.formatPath("api"));
    }

    @Test
    void formatPath_withLeadingSlash_keepsSlash() {
        assertEquals("/api", WebUtils.formatPath("/api"));
    }

    @Test
    void formatPath_withTrailingSlash_removesIt() {
        assertEquals("/api", WebUtils.formatPath("/api/"));
    }

    @Test
    void formatPath_root_returnsEmpty() {
        // formatPath("/") strips trailing slash → ""
        assertEquals("", WebUtils.formatPath("/"));
    }

    @Test
    void formatPath_withBothSlashes_formatsCorrectly() {
        assertEquals("/api/user", WebUtils.formatPath("api/user/"));
    }

    @Test
    void formatPath_empty_returnsEmpty() {
        // formatPath("") → adds leading / → "/" → strips trailing / → ""
        assertEquals("", WebUtils.formatPath(""));
    }

    // ==================== pathJoin ====================

    @Test
    void pathJoin_bothNormal_joinsWithSingleSlash() {
        assertEquals("/api/user", WebUtils.pathJoin("/api/", "/user/"));
    }

    @Test
    void pathJoin_withoutLeadingSlash() {
        assertEquals("/api/user", WebUtils.pathJoin("api", "user"));
    }

    @Test
    void pathJoin_firstNull_returnsSecond() {
        assertEquals("/test", WebUtils.pathJoin(null, "test/"));
    }

    @Test
    void pathJoin_secondNull_returnsFirst() {
        assertEquals("/api", WebUtils.pathJoin("/api", null));
    }

    @Test
    void pathJoin_bothNull_returnsRoot() {
        assertEquals("/", WebUtils.pathJoin(null, null));
    }

    @Test
    void pathJoin_bothEmpty_returnsRoot() {
        assertEquals("/", WebUtils.pathJoin("", ""));
    }

    @Test
    void pathJoin_firstEmpty_returnsSecond() {
        assertEquals("/user", WebUtils.pathJoin("", "/user/"));
    }

    @Test
    void pathJoin_secondEmpty_returnsFirst() {
        assertEquals("/api", WebUtils.pathJoin("/api/", ""));
    }

    @Test
    void pathJoin_withSpaces_trimsAndJoins() {
        assertEquals("/api/user", WebUtils.pathJoin("  /api/  ", "  /user/  "));
    }

    @Test
    void pathJoin_multiSegment_joinsCorrectly() {
        assertEquals("/api/v1/user", WebUtils.pathJoin("/api/v1", "/user"));
    }

    @Test
    void pathJoin_deepPath_joinsCorrectly() {
        assertEquals("/a/b/c/d", WebUtils.pathJoin("/a/b", "/c/d"));
    }

    // ==================== fragment / query 切分 ====================
    // 共同不变量：fragment 内的 '?' 不是 query 起点（RFC 3986 §3.5）。四条用例成组，
    // 任何一条单独改动都会打破「切片拼回去等于原串」的约束。

    @Test
    void stripFragment_noFragment_returnsSame() {
        assertEquals("/a/b?x=1", WebUtils.stripFragment("/a/b?x=1"));
    }

    @Test
    void stripFragment_fragmentAfterQuery_keepsQuery() {
        assertEquals("/a/b?x=1", WebUtils.stripFragment("/a/b?x=1#sec"));
    }

    @Test
    void stripFragment_fragmentBeforeQuestionMark_dropsItAll() {
        // 这是本组的关键用例：'?' 落在 fragment 内，不属于 query
        assertEquals("/a/b", WebUtils.stripFragment("/a/b#sec?x=1"));
    }

    @Test
    void stripFragment_null_returnsEmpty() {
        assertEquals("", WebUtils.stripFragment(null));
    }

    @Test
    void fragmentPart_withFragment_includesHash() {
        assertEquals("#sec", WebUtils.fragmentPart("/a/b#sec"));
    }

    @Test
    void fragmentPart_withoutFragment_returnsEmpty() {
        assertEquals("", WebUtils.fragmentPart("/a/b"));
    }

    @Test
    void fragmentPart_fragmentContainsQuestionMark_keptVerbatim() {
        assertEquals("#sec?x=1", WebUtils.fragmentPart("/a/b#sec?x=1"));
    }

    @Test
    void fragmentPart_null_returnsEmpty() {
        assertEquals("", WebUtils.fragmentPart(null));
    }

    @Test
    void queryPart_queryBeforeFragment_returnsWithQuestionMark() {
        assertEquals("?x=1", WebUtils.queryPart("/a/b?x=1#sec"));
    }

    @Test
    void queryPart_questionMarkInsideFragment_returnsEmpty() {
        assertEquals("", WebUtils.queryPart("/a/b#sec?x=1"));
    }

    @Test
    void queryPart_noQuery_returnsEmpty() {
        assertEquals("", WebUtils.queryPart("/a/b"));
    }

    @Test
    void queryPart_trailingQuestionMark_returnsQuestionMarkOnly() {
        assertEquals("?", WebUtils.queryPart("/a/b?"));
    }

    @Test
    void pathPart_withQueryAndFragment_returnsPath() {
        assertEquals("/a/b", WebUtils.pathPart("/a/b?x=1#sec"));
    }

    @Test
    void pathPart_questionMarkInsideFragment_returnsPath() {
        assertEquals("/a/b", WebUtils.pathPart("/a/b#sec?x=1"));
    }

    @Test
    void pathPart_absoluteUrl_keepsAuthority() {
        assertEquals("http://host:8080/a", WebUtils.pathPart("http://host:8080/a?x=1#f"));
    }

    @Test
    void parts_reassembled_equalOriginal() {
        String url = "http://host:8080/a;jsessionid=ABC?x=1&y=2#sec?z=3";
        assertEquals(url, WebUtils.pathPart(url) + WebUtils.queryPart(url) + WebUtils.fragmentPart(url));
    }

    // ==================== findAllSlashIndices ====================

    @Test
    void findAllSlashIndices_null_returnsEmpty() {
        assertArrayEquals(new int[0], WebUtils.findAllSlashIndices(null));
    }

    @Test
    void findAllSlashIndices_empty_returnsEmpty() {
        assertArrayEquals(new int[0], WebUtils.findAllSlashIndices(""));
    }

    @Test
    void findAllSlashIndices_noSlash_returnsEmpty() {
        assertArrayEquals(new int[0], WebUtils.findAllSlashIndices("abc"));
    }

    @Test
    void findAllSlashIndices_singleSlash() {
        assertArrayEquals(new int[] { 0 }, WebUtils.findAllSlashIndices("/abc"));
    }

    @Test
    void findAllSlashIndices_multipleSlashes() {
        assertArrayEquals(new int[] { 0, 4, 7 }, WebUtils.findAllSlashIndices("/api/v1/user"));
    }

    @Test
    void findAllSlashIndices_trailingSlash() {
        assertArrayEquals(new int[] { 0, 4 }, WebUtils.findAllSlashIndices("/api/"));
    }

    @Test
    void findAllSlashIndices_rootOnly() {
        assertArrayEquals(new int[] { 0 }, WebUtils.findAllSlashIndices("/"));
    }

    @Test
    void findAllSlashIndices_consecutiveSlashes() {
        assertArrayEquals(new int[] { 0, 1, 2 }, WebUtils.findAllSlashIndices("///"));
    }

    @Test
    void findAllSlashIndices_noLeadingSlash() {
        assertArrayEquals(new int[] { 3, 5 }, WebUtils.findAllSlashIndices("abc/d/e"));
    }
}
