package com.gdou.agent.eval;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 执行结果比对：比数据，不比 SQL 文本。
 *
 * 一条 SQL 有无数种写法能得到同一答案，文本比对会误杀正确答案；反过来，
 * 语法不同但结果不同才是真错。所以判定只看两边执行出来的结果集。
 *
 * 归一化规则（顺序都有讲究）：
 * 1. 列数不同 → 直接判错（答非所问，不该放过）；开启 allowExtraColumns 时改为
 *    「按列名投影后再比」，见 {@link #compare(List, List, boolean, boolean)}。
 * 2. 列别名、行序、列序不参与判定：关系代数不保证顺序。
 * 3. 唯一例外：gold SQL 带 ORDER BY 时行序本身是答案（「退款率从高到低」），
 *    此时严格比对行序。
 * 4. 数值按「去尾零后精确字符串」比：4.0 与 4 视为相同，4.1 与 4.10 也相同，
 *    但 4.11 与 4.1 不同 —— 不能用 double 相等，浮点误差会把正确答案判错。
 */
public final class ResultMatcher {

    private ResultMatcher() {}

    /** 比对结论：是否一致 + 不一致的类型（写进 eval_case_result.error_type） */
    public record Outcome(boolean match, String errorType, String detail) {
        static Outcome ok() {
            return new Outcome(true, null, null);
        }

        static Outcome ok(String detail) {
            return new Outcome(true, null, detail);
        }

        static Outcome fail(String type, String detail) {
            return new Outcome(false, type, detail);
        }
    }

    /** 严格口径：列数必须相等 */
    public static Outcome compare(List<Map<String, Object>> gold, List<Map<String, Object>> actual, boolean ordered) {
        return compare(gold, actual, ordered, false);
    }

    /**
     * 可选口径：允许多返回列。
     *
     * 多给一列对用户是净收益（看到「退款原因」的同时看到「笔数」），不该判错。但不能简单
     * 放成「gold 列集合是 actual 的子集」——那样会连粒度一起放过：gold 是
     * `品类 + SUM(金额) GROUP BY 品类`（4 行），模型给 `品类 + 日期 + SUM(金额) GROUP BY 品类, 日期`
     * （400 行），列集合是超集，但 SUM 的含义已经从「品类总额」变成「品类每日额」。
     *
     * 所以做法是「按列名投影」：gold 的每个列名都要在 actual 里找到同名的一列，多出来的列
     * 丢弃、只拿 gold 那几列往下比分。投影之后行数、行序、值仍然严格比 ——
     * 粒度被改过时行数必然不同，照样判错。代价是模型给 gold 列起了别名就对不上，
     * 退回 schema_wrong：宁可判保守，也不猜「哪一列对应哪一列」。
     */
    public static Outcome compare(List<Map<String, Object>> gold, List<Map<String, Object>> actual,
                                  boolean ordered, boolean allowExtraColumns) {
        if (gold == null || actual == null) {
            return Outcome.fail("runtime_error", "一侧没有结果集");
        }
        if (gold.isEmpty() && actual.isEmpty()) {
            return Outcome.ok();
        }
        int goldCols = gold.isEmpty() ? 0 : gold.get(0).size();
        int actualCols = actual.isEmpty() ? 0 : actual.get(0).size();
        String note = null;
        if (goldCols != actualCols) {
            // 只有「actual 比 gold 宽」才可能是多给列；gold 为空、actual 为空、actual 更窄都直接判错
            if (!allowExtraColumns || gold.isEmpty() || actual.isEmpty() || actualCols < goldCols) {
                return Outcome.fail("schema_wrong", "列数不一致：gold=" + goldCols + ", actual=" + actualCols);
            }
            List<String> goldNames = new ArrayList<>(gold.get(0).keySet());
            Set<String> actualNames = actual.get(0).keySet();
            if (!actualNames.containsAll(goldNames)) {
                List<String> missing = goldNames.stream().filter(n -> !actualNames.contains(n)).toList();
                return Outcome.fail("schema_wrong", "列数不一致且 gold 列名缺失：" + missing
                        + "，gold=" + goldCols + ", actual=" + actualCols);
            }
            List<String> extra = actualNames.stream().filter(n -> !goldNames.contains(n)).toList();
            actual = project(actual, goldNames);
            note = "已按列名投影，忽略额外列 " + extra;
        }

        List<List<String>> goldRows = toRows(gold);
        List<List<String>> actualRows = toRows(actual);

        if (ordered) {
            if (goldRows.size() != actualRows.size()) {
                return Outcome.fail("row_count", "行数不一致：gold=" + goldRows.size() + ", actual=" + actualRows.size());
            }
            for (int i = 0; i < goldRows.size(); i++) {
                if (!goldRows.get(i).equals(actualRows.get(i))) {
                    return Outcome.fail("row_order",
                            "第 " + (i + 1) + " 行不同：gold=" + goldRows.get(i) + ", actual=" + actualRows.get(i));
                }
            }
            return Outcome.ok(note);
        }

        // 无序：行集合按「行内值排序」做签名，列集合按「列内值排序」做签名，两者都相等才算一致。
        // 只比行会放过列错位（a,b 写成 b,a 且都是数字时签名相同），只比列会放过行错位。
        if (!signature(goldRows, true).equals(signature(actualRows, true))) {
            return Outcome.fail("value_mismatch",
                    "行集合不同：gold=" + sizeOf(goldRows) + " 行, actual=" + sizeOf(actualRows) + " 行");
        }
        if (!signature(goldRows, false).equals(signature(actualRows, false))) {
            return Outcome.fail("column_mismatch", "列集合不同（列错位或取值不同）");
        }
        return Outcome.ok(note);
    }

    /**
     * 只保留 gold 指定的那几列，列序也按 gold 走。
     * 用 LinkedHashMap 重建行：下游 toRows 依赖 Map 的迭代顺序当列序。
     */
    private static List<Map<String, Object>> project(List<Map<String, Object>> rows, List<String> names) {
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> kept = new LinkedHashMap<>(names.size());
            for (String n : names) {
                kept.put(n, row.get(n));
            }
            out.add(kept);
        }
        return out;
    }

    /** Map 的迭代顺序就是结果集列序（driver 用 LinkedHashMap），这里保留它 */
    private static List<List<String>> toRows(List<Map<String, Object>> rows) {
        List<List<String>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            List<String> cells = new ArrayList<>(row.size());
            for (Object v : row.values()) {
                cells.add(canon(v));
            }
            out.add(cells);
        }
        return out;
    }

    /**
     * byRow=true：每行内部排序后再整体排序（忽略列序，比较「有哪些行」）
     * byRow=false：转置后每列内部排序再整体排序（忽略行序，比较「每列有哪些值」）
     */
    private static List<List<String>> signature(List<List<String>> rows, boolean byRow) {
        List<List<String>> units = new ArrayList<>();
        if (rows.isEmpty()) {
            return units;
        }
        if (byRow) {
            for (List<String> r : rows) {
                List<String> copy = new ArrayList<>(r);
                Collections.sort(copy);
                units.add(copy);
            }
        } else {
            int cols = rows.get(0).size();
            for (int c = 0; c < cols; c++) {
                List<String> col = new ArrayList<>(rows.size());
                for (List<String> r : rows) {
                    col.add(r.get(c));
                }
                Collections.sort(col);
                units.add(col);
            }
        }
        units.sort((a, b) -> String.join("\u0001", a).compareTo(String.join("\u0001", b)));
        return units;
    }

    private static int sizeOf(List<List<String>> rows) {
        return rows.size();
    }

    /**
     * 值归一：数值统一去尾零，时间统一 ISO 字符串，null 单独标记。
     * 服务端可能把 SUM 返回成 BigDecimal("1234.500")，也可能返回 Double 1234.5，
     * 两者是同一个答案，不能因为类型不同判错。
     */
    static String canon(Object v) {
        if (v == null) {
            return "\u0000NULL";
        }
        if (v instanceof BigDecimal bd) {
            BigDecimal s = bd.stripTrailingZeros();
            // stripTrailingZeros 会把 1000 变成 1E+3，toPlainString 保证还原成 1000
            return s.scale() < 0 ? s.setScale(0).toPlainString() : s.toPlainString();
        }
        if (v instanceof Double || v instanceof Float) {
            double d = ((Number) v).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                return String.valueOf(d);
            }
            return BigDecimal.valueOf(d).setScale(6, java.math.RoundingMode.HALF_UP)
                    .stripTrailingZeros().toPlainString();
        }
        if (v instanceof Number n) {
            return n.toString();
        }
        String s = String.valueOf(v).trim();
        // 时间戳统一成秒精度字符串，避免 .0 / 毫秒尾巴造成假差异
        if (v instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime().toString();
        }
        return s;
    }
}
