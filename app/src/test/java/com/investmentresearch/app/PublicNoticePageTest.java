package com.investmentresearch.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.investmentresearch.core.compliance.PublicNotice;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** 页面常驻条和复制导出走同一句声明，不依赖模型。 */
class PublicNoticePageTest {

    @Test
    void chat_trading_page_and_copy_carry_the_disclaimer() throws Exception {
        Path root = repoRoot();
        String html = Files.readString(root.resolve("frontend/index.html"), StandardCharsets.UTF_8);
        String js = Files.readString(root.resolve("frontend/app.js"), StandardCharsets.UTF_8);

        assertThat(count(html, PublicNotice.RESEARCH)).isGreaterThanOrEqualTo(2);
        assertThat(html).contains("class=\"disclaimer\"");
        assertThat(html).contains("class=\"trading-disclaimer\"");
        assertThat(html).contains(PublicNotice.SIMULATED_TRADING);
        assertThat(js).contains(PublicNotice.RESEARCH);
        assertThat(js).contains("withDisclaimer");
    }

    private static int count(String text, String needle) {
        int found = 0;
        int from = 0;
        while (true) {
            int at = text.indexOf(needle, from);
            if (at < 0) {
                return found;
            }
            found++;
            from = at + needle.length();
        }
    }

    /** Surefire 的工作目录是 {@code app/}。 */
    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            if (Files.isDirectory(dir.resolve("frontend")) && Files.isDirectory(dir.resolve("core"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("找不到仓库根目录");
    }
}
