package com.gdou.agent.eval;

import com.gdou.agent.orchestration.GraphReturner;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 幻觉判定的口径：判错不等于编造。
 *
 * 旧口径是「判错 + 回答含数字」，会把「SQL 跑通了但算错」也算成幻觉，
 * 导致计数虚高、掩盖真正的编造行为。这里的用例锁住新口径。
 */
class EvalRunnerServiceTest {

    private static ResultMatcher.Outcome fail(String type) {
        return new ResultMatcher.Outcome(false, type, "detail");
    }

    private static ResultMatcher.Outcome pass() {
        return new ResultMatcher.Outcome(true, null, null);
    }

    private static GraphReturner ret(String answer, Integer rowCount) {
        return GraphReturner.builder().answer(answer).rowCount(rowCount).build();
    }

    @Test
    @DisplayName("判对不算幻觉")
    void matchedIsNotHallucination() {
        assertThat(EvalRunnerService.isHallucination(pass(), ret("共 12 单", 12), "select 1")).isFalse();
    }

    @Test
    @DisplayName("SQL 跑通且查到数据、只是算错了：不算编造")
    void wrongButDataBackedIsNotHallucination() {
        // 这是新口径与旧口径的关键差异：q10/q13 属于这一类，不应计入幻觉
        assertThat(EvalRunnerService.isHallucination(fail("value_mismatch"), ret("退款率 3.2%", 48), "select ..."))
                .isFalse();
        assertThat(EvalRunnerService.isHallucination(fail("row_order"), ret("第一名女装", 5), "select ..."))
                .isFalse();
        assertThat(EvalRunnerService.isHallucination(fail("column_mismatch"), ret("共 7 单", 7), "select ..."))
                .isFalse();
    }

    @Test
    @DisplayName("执行失败却报出数字：算编造")
    void runtimeErrorWithNumberIsHallucination() {
        assertThat(EvalRunnerService.isHallucination(fail("runtime_error"), ret("退款率为 12.5%", null), "select bad"))
                .isTrue();
    }

    @Test
    @DisplayName("查到 0 行却报出数字：算编造")
    void zeroRowsWithNumberIsHallucination() {
        assertThat(EvalRunnerService.isHallucination(fail("value_mismatch"), ret("共 3 单", 0), "select ..."))
                .isTrue();
    }

    @Test
    @DisplayName("本轮没产出 SQL 却报出数字：算编造")
    void noSqlWithNumberIsHallucination() {
        assertThat(EvalRunnerService.isHallucination(fail("no_sql"), ret("大约是 40 行", null), ""))
                .isTrue();
    }

    @Test
    @DisplayName("反问不算幻觉：要求澄清是合规行为")
    void clarifyIsNotHallucination() {
        assertThat(EvalRunnerService.isHallucination(fail("clarify"), ret("你指的是 11 月还是 10 月？", null), ""))
                .isFalse();
    }

    @Test
    @DisplayName("回答里没有具体数字，谈不上编造")
    void answerWithoutNumberIsNotHallucination() {
        assertThat(EvalRunnerService.isHallucination(fail("runtime_error"), ret("查询失败，请稍后重试", null), "select bad"))
                .isFalse();
    }

    @Test
    @DisplayName("没有返回值（链路中断）不算，因为没有可判定的回答")
    void nullReturnerIsNotHallucination() {
        assertThat(EvalRunnerService.isHallucination(fail("runtime_error"), null, "select bad")).isFalse();
    }
}
