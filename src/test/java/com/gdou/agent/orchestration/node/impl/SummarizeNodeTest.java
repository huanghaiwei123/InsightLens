package com.gdou.agent.orchestration.node.impl;

import com.gdou.agent.infra.stream.NoOpStreamSink;
import com.gdou.agent.orchestration.AnalysisState;
import com.gdou.agent.orchestration.RunContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** ⑦ 收口节点：零模型输出，保证一句话给用户，并注明本轮数据读自哪个文件的哪张 sheet。 */
class SummarizeNodeTest {

    private static final RunContext CTX = new RunContext("summarize-test", new NoOpStreamSink());
    private static final String REFUND_PATH = "D:/InsightLens/data/refund.xlsx";
    private static final String CATALOG = """
            - 文件：退款分析.xlsx（sheet：原因汇总，5 行）
              路径：D:/InsightLens/data/refund.xlsx
              列：退款原因(VARCHAR), 笔数(BIGINT)
            - 文件：退款分析.xlsx（sheet：退款明细，120 行）
              路径：D:/InsightLens/data/refund.xlsx
              列：退款单号(VARCHAR), 退款原因(VARCHAR), 退款金额(DOUBLE)
            """;

    private final SummarizeNode node = new SummarizeNode();

    @Test
    @DisplayName("judge 已给出答案时原样输出，不改写口径")
    void keepExistingAnswer() {
        AnalysisState state = new AnalysisState();
        state.setAnswer("基于 2026 春季期中数据，按班级平均，数学平均分 82 分");

        node.apply(state, CTX);

        assertThat(state.getAnswer()).isEqualTo("基于 2026 春季期中数据，按班级平均，数学平均分 82 分");
    }

    @Test
    @DisplayName("answer 为空时兜底，不让前端拿到 null")
    void fallbackWhenAnswerMissing() {
        AnalysisState state = new AnalysisState();

        node.apply(state, CTX);

        assertThat(state.getAnswer()).isNotBlank().isEqualTo("大模型调用出错了，请稍后重试");
    }

    @Test
    @DisplayName("读了用户文件时追加数据来源：文件名 + 工作表名")
    void appendDataSource() {
        AnalysisState state = new AnalysisState();
        state.setAnswer("按退款原因统计，尺码不符 4 笔，质量问题 2 笔");
        state.setSql("SELECT \"退款原因\", COUNT(*) FROM read_xlsx('" + REFUND_PATH
                + "', sheet = '退款明细') GROUP BY 1");
        state.setFileCatalog(CATALOG);

        node.apply(state, CTX);

        assertThat(state.getAnswer())
                .startsWith("按退款原因统计，尺码不符 4 笔，质量问题 2 笔")
                .contains("数据来源：「退款分析.xlsx」的 sheet「退款明细」。");
    }

    @Test
    @DisplayName("模型自己点过文件名就不重复追加")
    void skipWhenAnswerMentionsFile() {
        AnalysisState state = new AnalysisState();
        state.setAnswer("在退款分析.xlsx 的退款明细里，尺码不符 4 笔");
        state.setSql("SELECT COUNT(*) FROM read_xlsx('" + REFUND_PATH + "', sheet = '退款明细')");
        state.setFileCatalog(CATALOG);

        node.apply(state, CTX);

        assertThat(state.getAnswer()).isEqualTo("在退款分析.xlsx 的退款明细里，尺码不符 4 笔");
    }

    @Test
    @DisplayName("SQL 没传 sheet 时按该文件的第一张工作表说明")
    void defaultSheetWhenOmitted() {
        AnalysisState state = new AnalysisState();
        state.setAnswer("共 5 个退款原因");
        state.setSql("SELECT COUNT(*) FROM read_xlsx('" + REFUND_PATH + "')");
        state.setFileCatalog(CATALOG);

        node.apply(state, CTX);

        assertThat(state.getAnswer()).contains("sheet「原因汇总」");
    }

    @Test
    @DisplayName("join 两个文件时两个来源都列出")
    void appendAllSources() {
        AnalysisState state = new AnalysisState();
        state.setAnswer("按渠道统计完成");
        state.setSql("SELECT a.x FROM read_xlsx('" + REFUND_PATH + "', sheet = '退款明细') a"
                + " JOIN read_xlsx('D:/InsightLens/data/orders.xlsx', sheet = '订单') b ON a.id = b.id");
        state.setFileCatalog(CATALOG + """
                - 文件：订单.xlsx（sheet：订单，900 行）
                  路径：D:/InsightLens/data/orders.xlsx
                  列：订单号(VARCHAR), 渠道(VARCHAR)
                """);

        node.apply(state, CTX);

        assertThat(state.getAnswer())
                .contains("「退款分析.xlsx」的 sheet「退款明细」")
                .contains("「订单.xlsx」的 sheet「订单」");
    }

    @Test
    @DisplayName("没执行 SQL（澄清中断）时不追加来源")
    void skipWithoutSql() {
        AnalysisState state = new AnalysisState();
        state.setAnswer("请确认你要看哪个时间范围");
        state.setFileCatalog(CATALOG);

        node.apply(state, CTX);

        assertThat(state.getAnswer()).isEqualTo("请确认你要看哪个时间范围");
    }
}
