package com.investmentresearch.core.compliance;

/**
 * 公开页面与每条成功回答末尾的固定提示。
 *
 * <p>这是产品侧的展示约束，用来降低输出被看成证券投资咨询的风险，不是法律结论。对外发布前仍需持牌法律审核。
 */
public final class PublicNotice {
    /** 聊天回答末尾、聊天区常驻条、复制导出。 */
    public static final String RESEARCH =
            "以上内容仅为公开信息的整理与情景说明，不构成证券投资咨询，也不构成任何买卖、仓位或目标价建议。市场有风险，决策请独立判断。";

    /** 模拟盘页面常驻，并追加到每个交易阶段回答末尾。 */
    public static final String SIMULATED_TRADING =
            "模拟盘的历史结果不代表未来收益。模拟成交未计入滑点，费用也不完整。以上内容不构成证券投资咨询或任何实盘操作建议。";

    private PublicNotice() {}

    /** 保证 {@code notice} 出现在正文末尾，且不重复追加同一句。 */
    public static String append(String text, String notice) {
        String body = text == null ? "" : stripTrailing(text);
        if (body.endsWith(notice)) {
            return body;
        }
        if (body.isEmpty()) {
            return notice;
        }
        return body + "\n\n" + notice;
    }

    /**
     * 已经推给页面的正文还没以 {@code notice} 结尾时，返回需要再推的增量。
     *
     * <p>尚未流出任何正文时返回完整 {@code full}，避免页面先闪出一句声明、再被整段回答替换。模型草稿和最终正文不一致时，只补声明本身。
     */
    public static String streamSuffix(String streamed, String full, String notice) {
        String soFar = streamed == null ? "" : streamed;
        if (stripTrailing(soFar).endsWith(notice)) {
            return "";
        }
        if (soFar.isEmpty()) {
            return full == null ? notice : full;
        }
        if (full != null && full.startsWith(soFar)) {
            return full.substring(soFar.length());
        }
        return (soFar.endsWith("\n") ? "\n" : "\n\n") + notice;
    }

    private static String stripTrailing(String text) {
        int end = text.length();
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }
}
