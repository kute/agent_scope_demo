package org.example.scaffold.component.compaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import io.agentscope.harness.agent.memory.compaction.ToolResultEvictionConfig;
import org.example.scaffold.properties.CompactionProperties;
import org.junit.jupiter.api.Test;

/**
 * 上下文压缩治理测试：摘要清洗、上一份摘要回退、阈值配置化与默认行为兼容。
 */
class CompactionSummaryTest {

    @Test
    void shouldExtractLastSummaryTagAndStripPrefixes() {
        assertEquals("示例内容", SummaryMessageSanitizer.extract("示例 <summary>示例内容</summary>"));
        assertEquals("最终总结\n第二行 内容", SummaryMessageSanitizer.extract(
                "```markdown\n摘要：  最终总结\n第二行  内容\n```"));
        String withTag = "前置\n<summary>结论文本</summary>\n后置<summary>最终摘要</summary>";
        assertEquals("最终摘要", SummaryMessageSanitizer.extract(withTag));
    }

    @Test
    void shouldTreatBlankOrPrefixOnlyAsEmpty() {
        assertTrue(SummaryMessageSanitizer.isEmpty(null));
        assertTrue(SummaryMessageSanitizer.isEmpty("   "));
        assertTrue(SummaryMessageSanitizer.isEmpty("<summary>  </summary>"));
        assertTrue(SummaryMessageSanitizer.isEmpty("摘要："));
        assertFalse(SummaryMessageSanitizer.isEmpty("有效摘要"));
        assertEquals("", SummaryMessageSanitizer.extract("Summary:"));
    }

    @Test
    void shouldTruncateAndFallbackToPreviousSummary() {
        String longText = "一二三四五六七八九十";
        String truncated = SummaryMessageSanitizer.sanitize(longText, 6);
        assertEquals("一二三...", truncated);
        assertEquals(6, truncated.length());

        assertEquals("新摘要", SummaryMessageSanitizer.resolve("新摘要", "旧摘要", 100));
        assertEquals("旧摘要", SummaryMessageSanitizer.resolve("摘要：", "旧摘要", 100));
        assertEquals("旧...", SummaryMessageSanitizer.resolve("", "旧摘要内容", 4));
        assertEquals("", SummaryMessageSanitizer.resolve(null, null, 100));
        assertEquals("abc", SummaryMessageSanitizer.sanitize("abc", 0));
    }

    @Test
    void shouldNormalizeForCompareCaseInsensitively() {
        assertEquals("summary", SummaryMessageSanitizer.normalizeForCompare("Summary: SUMMARY"));
        assertEquals("", SummaryMessageSanitizer.normalizeForCompare(null));
    }

    @Test
    void shouldUseHistoricalDefaultsForCompactionConfig() {
        CompactionConfiguration configuration =
                new CompactionConfiguration(new CompactionProperties());
        CompactionConfig config = configuration.compactionConfig();

        assertEquals(30, config.getTriggerMessages());
        assertEquals(10, config.getKeepMessages());
        assertEquals(2000, config.getTruncateArgsConfig().getMaxArgLength());
        assertTrue(config.isFlushBeforeCompact());
        assertTrue(config.isOffloadBeforeCompact());
        assertFalse(configuration.summaryPrompt().isBlank());
        assertTrue(configuration.summaryPrompt().contains("摘要"));
        assertTrue(config.getSummaryPrompt() != null && config.getSummaryPrompt().contains("摘要"));
        assertEquals(ToolResultEvictionConfig.defaults().getMaxResultChars(),
                configuration.toolResultEvictionConfig().getMaxResultChars());
    }

    @Test
    void shouldApplyOverriddenCompactionProperties() {
        CompactionProperties properties = new CompactionProperties();
        properties.setTriggerMessages(50);
        properties.setKeepMessages(15);
        properties.setTruncateArgLength(500);
        properties.setTriggerTokens(12000);
        properties.setFlushBeforeCompact(false);
        properties.setOffloadBeforeCompact(false);

        CompactionConfig config = new CompactionConfiguration(properties).compactionConfig();

        assertEquals(50, config.getTriggerMessages());
        assertEquals(15, config.getKeepMessages());
        assertEquals(500, config.getTruncateArgsConfig().getMaxArgLength());
        assertEquals(12000, config.getTriggerTokens());
        assertFalse(config.isFlushBeforeCompact());
        assertFalse(config.isOffloadBeforeCompact());
    }

    @Test
    void shouldSkipArgTruncationWhenLimitIsZero() {
        CompactionProperties properties = new CompactionProperties();
        properties.setTruncateArgLength(0);
        CompactionConfig config = new CompactionConfiguration(properties).compactionConfig();
        assertTrue(config.getTruncateArgsConfig() == null
                || config.getTruncateArgsConfig().getMaxArgLength() <= 0);
    }
}
