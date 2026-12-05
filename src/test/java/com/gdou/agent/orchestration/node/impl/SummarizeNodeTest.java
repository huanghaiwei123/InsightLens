package com.gdou.agent.orchestration.node.impl;

import com.gdou.agent.infra.stream.NoOpStreamSink;
import com.gdou.agent.orchestration.AnalysisState;
import com.gdou.agent.orchestration.RunContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** ⑦ 收口节点：零模型输出，只负责保证一定有一句话给用户。 */
class SummarizeNodeTest {

    private static final RunContext CTX = new RunContext("summarize-test", new NoOpStreamSink());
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
    @DisplayName("本轮读了有内部矛盾的文件：回答后追加数据提示，且提示可读")
    void appendsDataWarningForUsedFile() {
        AnalysisState state = new AnalysisState();
        state.setAnswer("退款原因最多的是物流破损，共 10 笔。");
        state.setSql("select 退款原因 from read_xlsx('D:/data/excel/退款.xlsx', sheet = '退款明细') "
                + "group by 退款原因 order by count(*) desc limit 1");
        state.setDataWarnings(List.of("「退款.xlsx」的 sheet「原因汇总」与「退款明细」数字对不上："
                + "物流破损 汇总 11 / 明细 10。两张表不是按同一份明细统计的"));

        node.apply(state, CTX);

        assertThat(state.getAnswer())
                .startsWith("退款原因最多的是物流破损，共 10 笔。")
                .contains("数据提示：")
                .contains("物流破损 汇总 11 / 明细 10")
                // 追加上去的必须是「用户该怎么办」，不是把内部术语丢给用户
                .contains("请核对原始文件");
    }

    @Test
    @DisplayName("矛盾在别的文件里：本轮没读它就不提示，避免反复打扰")
    void skipsWarningForUnrelatedFile() {
        AnalysisState state = new AnalysisState();
        state.setAnswer("各会员等级充值金额合计已列出。");
        state.setSql("select 会员等级 from read_xlsx('D:/data/excel/会员充值.xlsx', sheet = '充值') "
                + "group by 会员等级");
        state.setDataWarnings(List.of("「退款.xlsx」的 sheet「原因汇总」与「退款明细」数字对不上："
                + "物流破损 汇总 11 / 明细 10。两张表不是按同一份明细统计的"));

        node.apply(state, CTX);

        assertThat(state.getAnswer()).doesNotContain("数据提示").isEqualTo("各会员等级充值金额合计已列出。");
    }

    @Test
    @DisplayName("没有执行 SQL（澄清中断/修正耗尽）：没有数字可被误读，不提示")
    void noWarningWithoutSql() {
        AnalysisState state = new AnalysisState();
        state.setAnswer("按现有条件没查到记录。");
        state.setDataWarnings(List.of("「退款.xlsx」的 sheet「原因汇总」与「退款明细」数字对不上："
                + "物流破损 汇总 11 / 明细 10。两张表不是按同一份明细统计的"));

        node.apply(state, CTX);

        assertThat(state.getAnswer()).isEqualTo("按现有条件没查到记录。");
    }
}
