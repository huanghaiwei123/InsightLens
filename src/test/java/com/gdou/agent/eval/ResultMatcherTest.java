package com.gdou.agent.eval;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 判定规则单测：这些结论直接决定评测数字是否可信 —— 判定放宽会把错答案算成对，
 * 判定收紧会把对答案算成错，两种情况都会让人对着假的准确率改代码。
 *
 * 同时锁住 error_type 的取值：它落在 eval_case_result 表里，改名会让历史跑批无法对比。
 *
 * 纯函数、不启动 Spring、不连 DuckDB、不调模型。
 */
class ResultMatcherTest {

    /** 按顺序构造一行，key 顺序即结果集列序（driver 用 LinkedHashMap，这里刻意保持一致） */
    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }

    private static List<Map<String, Object>> rows(Map<String, Object>... rs) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rs) {
            out.add(r);
        }
        return out;
    }

    private static ResultMatcher.Outcome cmp(List<Map<String, Object>> gold,
                                            List<Map<String, Object>> actual,
                                            boolean ordered) {
        return ResultMatcher.compare(gold, actual, ordered);
    }

    // ---------------- 正常路径 ----------------

    @Test
    @DisplayName("结果完全相同判对")
    void identicalIsMatch() {
        List<Map<String, Object>> gold = rows(row("品类", "女装", "退款率", new BigDecimal("0.12")));
        List<Map<String, Object>> actual = rows(row("品类", "女装", "退款率", new BigDecimal("0.12")));

        assertThat(cmp(gold, actual, false).match()).isTrue();
    }

    @Test
    @DisplayName("无序时行序不同仍判对：关系代数不保证顺序")
    void rowOrderIgnoredWhenUnordered() {
        List<Map<String, Object>> gold = rows(row("a", 1, "b", 2), row("a", 3, "b", 4));
        List<Map<String, Object>> actual = rows(row("a", 3, "b", 4), row("a", 1, "b", 2));

        assertThat(cmp(gold, actual, false).match()).isTrue();
    }

    @Test
    @DisplayName("两侧都空判对")
    void bothEmptyIsMatch() {
        assertThat(cmp(new ArrayList<>(), new ArrayList<>(), false).match()).isTrue();
    }

    @Test
    @DisplayName("列别名不参与判定：同一列改名不影响结果比对")
    void columnAliasIgnored() {
        List<Map<String, Object>> gold = rows(row("count(*)", 7L));
        List<Map<String, Object>> actual = rows(row("工单数", 7));

        assertThat(cmp(gold, actual, false).match()).isTrue();
    }

    // ---------------- 失败路径：结构与取值 ----------------

    @Test
    @DisplayName("列数不同直接判错：答非所问不该放过")
    void columnCountMismatch() {
        List<Map<String, Object>> gold = rows(row("a", 1));
        List<Map<String, Object>> actual = rows(row("a", 1, "b", 2));

        ResultMatcher.Outcome o = cmp(gold, actual, false);
        assertThat(o.match()).isFalse();
        assertThat(o.errorType()).isEqualTo("schema_wrong");
    }

    @Test
    @DisplayName("值不同判 value_mismatch")
    void valueMismatch() {
        List<Map<String, Object>> gold = rows(row("a", 1), row("a", 3));
        List<Map<String, Object>> actual = rows(row("a", 1), row("a", 2));

        ResultMatcher.Outcome o = cmp(gold, actual, false);
        assertThat(o.match()).isFalse();
        assertThat(o.errorType()).isEqualTo("value_mismatch");
    }

    @Test
    @DisplayName("多行时列布局错位判 column_mismatch：只比行会放过，必须靠列签名兜住")
    void columnLayoutMismatch() {
        // 两组行内容的多重集合相同（都是 {1,2} 两行），但列的分布不同。
        // 这是「a,b 写成 b,a 且都是数字」的形态 —— 只比行会误判为一致。
        List<Map<String, Object>> gold = rows(row("a", 1, "b", 2), row("a", 1, "b", 2));
        List<Map<String, Object>> actual = rows(row("a", 2, "b", 1), row("a", 1, "b", 2));

        ResultMatcher.Outcome o = cmp(gold, actual, false);
        assertThat(o.match()).isFalse();
        assertThat(o.errorType()).isEqualTo("column_mismatch");
    }

    @Test
    @DisplayName("单行时列序不参与判定：这是双签名法的已知妥协，不是 bug")
    void singleRowColumnOrderIsTolerated() {
        // 单行两列且都是数值时，「列错位」与「列序不同」在数据上无法区分，
        // 而设计上列序不比，所以这里判对。若将来要求区分，得改用列名对齐后比对。
        List<Map<String, Object>> gold = rows(row("a", 1, "b", 2));
        List<Map<String, Object>> actual = rows(row("a", 2, "b", 1));

        assertThat(cmp(gold, actual, false).match()).isTrue();
    }

    // ---------------- 允许多返回列（allowExtraColumns） ----------------

    private static ResultMatcher.Outcome cmpExtra(List<Map<String, Object>> gold,
                                                  List<Map<String, Object>> actual,
                                                  boolean ordered) {
        return ResultMatcher.compare(gold, actual, ordered, true);
    }

    @Test
    @DisplayName("允许多列：按列名投影后一致即判对，多给的一列不算错")
    void extraColumnToleratedByProjection() {
        List<Map<String, Object>> gold = rows(row("退款原因", "商品质量"));
        List<Map<String, Object>> actual = rows(row("退款原因", "商品质量", "refund_count", 10L));

        ResultMatcher.Outcome o = cmpExtra(gold, actual, false);
        assertThat(o.match()).isTrue();
        assertThat(o.detail()).contains("忽略额外列").contains("refund_count");
    }

    @Test
    @DisplayName("多列但 gold 列名找不到：退回 schema_wrong，不猜哪一列对应哪一列")
    void extraColumnWithMissingGoldNameFails() {
        List<Map<String, Object>> gold = rows(row("退款原因", "商品质量"));
        List<Map<String, Object>> actual = rows(row("reason", "商品质量", "refund_count", 10L));

        ResultMatcher.Outcome o = cmpExtra(gold, actual, false);
        assertThat(o.match()).isFalse();
        assertThat(o.errorType()).isEqualTo("schema_wrong");
        assertThat(o.detail()).contains("列名缺失").contains("退款原因");
    }

    @Test
    @DisplayName("多列不放过粒度变化：行数变多说明 GROUP BY 变了，仍判错")
    void extraColumnDoesNotRescueGrainedChange() {
        // gold：品类总额 1 行；actual：按品类+日期分组 3 行。列是超集，但 SUM 含义已变
        List<Map<String, Object>> gold = rows(row("品类", "女装", "总额", 100L));
        List<Map<String, Object>> actual = rows(
                row("品类", "女装", "日期", "2026-11-01", "总额", 30L),
                row("品类", "女装", "日期", "2026-11-02", "总额", 40L),
                row("品类", "女装", "日期", "2026-11-03", "总额", 30L));

        ResultMatcher.Outcome o = cmpExtra(gold, actual, false);
        assertThat(o.match()).isFalse();
        assertThat(o.errorType()).isEqualTo("value_mismatch");
    }

    @Test
    @DisplayName("多列不放过取值错误：投影后值仍逐行一致")
    void extraColumnDoesNotHideWrongValue() {
        List<Map<String, Object>> gold = rows(row("品类", "女装", "退款率", "0.12"));
        List<Map<String, Object>> actual = rows(row("品类", "女装", "退款率", "0.21", "笔数", 8L));

        ResultMatcher.Outcome o = cmpExtra(gold, actual, false);
        assertThat(o.match()).isFalse();
        assertThat(o.errorType()).isEqualTo("value_mismatch");
    }

    @Test
    @DisplayName("允许多列时行序仍严格：ORDER BY 语义不能被额外列冲淡")
    void extraColumnKeepsOrderCheck() {
        List<Map<String, Object>> gold = rows(row("渠道", "A"), row("渠道", "B"));
        List<Map<String, Object>> actual = rows(
                row("渠道", "B", "rate", "0.3"),
                row("渠道", "A", "rate", "0.1"));

        ResultMatcher.Outcome o = cmpExtra(gold, actual, true);
        assertThat(o.match()).isFalse();
        assertThat(o.errorType()).isEqualTo("row_order");
    }

    @Test
    @DisplayName("actual 比 gold 窄时仍判错：投影只在「多给列」方向生效")
    void narrowerActualStillFails() {
        List<Map<String, Object>> gold = rows(row("a", 1, "b", 2));
        List<Map<String, Object>> actual = rows(row("a", 1));

        ResultMatcher.Outcome o = cmpExtra(gold, actual, false);
        assertThat(o.match()).isFalse();
        assertThat(o.errorType()).isEqualTo("schema_wrong");
    }

    // ---------------- 排序语义 ----------------

    @Test
    @DisplayName("gold 带 ORDER BY 且行序相反判 row_order：顺序本身就是答案")
    void orderMattersWhenGoldOrdered() {
        List<Map<String, Object>> gold = rows(row("品类", "生鲜", "退款率", "0.3"), row("品类", "女装", "退款率", "0.1"));
        List<Map<String, Object>> actual = rows(row("品类", "女装", "退款率", "0.1"), row("品类", "生鲜", "退款率", "0.3"));

        ResultMatcher.Outcome o = cmp(gold, actual, true);
        assertThat(o.match()).isFalse();
        assertThat(o.errorType()).isEqualTo("row_order");
    }

    @Test
    @DisplayName("gold 带 ORDER BY 且行数不同判 row_count")
    void rowCountMismatchWhenOrdered() {
        List<Map<String, Object>> gold = rows(row("a", 1), row("a", 2));
        List<Map<String, Object>> actual = rows(row("a", 1), row("a", 2), row("a", 3));

        ResultMatcher.Outcome o = cmp(gold, actual, true);
        assertThat(o.match()).isFalse();
        assertThat(o.errorType()).isEqualTo("row_count");
    }

    // ---------------- 数值归一化 ----------------

    @Test
    @DisplayName("4.0 与 4 是同一答案：不能用 double 相等，浮点误差会误杀")
    void trailingZerosIgnored() {
        List<Map<String, Object>> gold = rows(row("a", new BigDecimal("4.000")));
        List<Map<String, Object>> actual = rows(row("a", 4L));

        assertThat(cmp(gold, actual, false).match()).isTrue();
        assertThat(ResultMatcher.canon(new BigDecimal("4.000"))).isEqualTo("4");
    }

    @Test
    @DisplayName("4.10 与 4.1 相同，4.11 与 4.1 不同")
    void scaleCutsBothWays() {
        assertThat(ResultMatcher.canon(new BigDecimal("4.10")))
                .isEqualTo(ResultMatcher.canon(new BigDecimal("4.1")));
        assertThat(ResultMatcher.canon(new BigDecimal("4.11")))
                .isNotEqualTo(ResultMatcher.canon(new BigDecimal("4.1")));
    }

    @Test
    @DisplayName("1000 去尾零后不能变成 1E+3")
    void bigDecimalStaysPlain() {
        // stripTrailingZeros 会把 1000 变成 1E+3，若直接 toPlainString 前后不一致
        assertThat(ResultMatcher.canon(new BigDecimal("1000.00"))).isEqualTo("1000");
        assertThat(ResultMatcher.canon(new BigDecimal("1000"))).isEqualTo("1000");
    }

    @Test
    @DisplayName("Double 浮点尾巴按 6 位四舍五入后归一：0.1+0.2 与 0.3 相同")
    void doubleFloatingTailNormalized() {
        assertThat(ResultMatcher.canon(0.1 + 0.2))
                .isEqualTo(ResultMatcher.canon(new BigDecimal("0.3")));
    }

    // ---------------- 空值 ----------------

    @Test
    @DisplayName("null 与字符串 \"NULL\" 不同：单独标记避免把缺失值当成字面量")
    void nullIsNotLiteralNull() {
        List<Map<String, Object>> gold = rows(row("a", null));
        List<Map<String, Object>> actual = rows(row("a", "NULL"));

        ResultMatcher.Outcome o = cmp(gold, actual, false);
        assertThat(o.match()).isFalse();
        assertThat(o.errorType()).isEqualTo("value_mismatch");
        assertThat(ResultMatcher.canon(null)).isNotEqualTo(ResultMatcher.canon("NULL"));
    }

    @Test
    @DisplayName("一侧没有结果集判 runtime_error，不是值不一致")
    void nullSideIsRuntimeError() {
        ResultMatcher.Outcome o = cmp(rows(row("a", 1)), null, false);
        assertThat(o.match()).isFalse();
        assertThat(o.errorType()).isEqualTo("runtime_error");
    }
}
