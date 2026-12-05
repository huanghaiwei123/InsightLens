package com.gdou.agent.infra.quality;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 同一份 Excel 里多张 sheet 之间的数值一致性体检。
 *
 * 为什么需要它：用户上传的工作簿常把「明细」和「人工汇总」放在同一个文件里，两者由不同步骤
 * 抄写或统计，很容易对不上（线上真实案例：退款明细按原因数出「物流破损 10 笔」，同文件的
 * 「原因汇总」sheet 写着 11 笔）。数据是用户的，系统一不能改、二不该替用户判断谁对；但必须
 * 让用户知道——否则他拿着汇总表的数字去开会，连错在哪里都说不清。
 *
 * 判定纯代码、可复现，不用模型：
 * 1. 同文件里行数差 3 倍以上的两张 sheet 才配对：小的是「汇总候选」，大的是「明细」；
 * 2. 两表必须有同名的文本列作分组维度，否则无从比对；
 * 3. 汇总候选的数值列按列名判断语义：笔数/数量/次数… 与明细 COUNT(*) 比；
 *    金额/总额/合计… 与明细同名列的 SUM 比，明细没有同名列就跳过——宁可不报，不可错报；
 * 4. 逐分组比对：计数类任一格不等即报；金额类要求过半分组不等才报，避开精度噪声。
 *
 * 任意一步出错都降级为「本次不检查」：这只是提示，不能因为它让整个 schema 检索失败。
 */
@Slf4j
@Component
public class SheetConsistencyChecker {

    /** 最多产出几条提示：调用方会拼进回答里，多了就是噪声 */
    private static final int MAX_WARNINGS = 3;

    /** 一条提示里最多举几个不一致的例子 */
    private static final int MAX_DIFF_SAMPLES = 3;

    /** 明细行数至少是汇总候选的这么多倍，才认为两者是「明细 / 汇总」关系 */
    private static final int DETAIL_RATIO = 3;

    /** 金额类比对的相对容差：0.5% 以内视为相等，避开浮点与四舍五入 */
    private static final double SUM_TOLERANCE = 0.005;

    /** 列名含这些词 → 该数值列是「计数」语义，对应明细的 COUNT(*) */
    private static final Set<String> COUNT_WORDS = Set.of(
            "笔数", "数量", "条数", "次数", "个数", "人数", "单数", "件数", "单量", "票数",
            "count", "cnt", "num", "qty", "quantity");

    /** 列名含这些词 → 该数值列是「求和」语义，对应明细同名列的 SUM */
    private static final Set<String> SUM_WORDS = Set.of(
            "金额", "总额", "合计", "总和", "销售额", "价格", "收入", "花费", "成本", "费用",
            "amount", "sum", "total", "gmv", "revenue");

    @Autowired
    private JdbcTemplate jdbc;

    /** 一张 sheet 体检所需的全部事实，由 schema 检索节点在 DESCRIBE 之后提供 */
    public record Sheet(String fileName, String absolutePath, String sheetName, List<Column> columns) {

        List<String> textColumns() {
            List<String> out = new ArrayList<>();
            for (Column c : columns) {
                if (isText(c.type())) {
                    out.add(c.name());
                }
            }
            return out;
        }
    }

    public record Column(String name, String type) {}

    /** 计数 / 求和 两种可校验的语义 */
    private enum Semantics { COUNT, SUM }

    /** 一条「汇总值 vs 明细值」的差异记录，按差距排序后取前几条进提示 */
    private record Diff(String key, double summary, double detail) {
        double gap() {
            return Math.abs(summary - detail);
        }
    }

    /**
     * @return 面向用户的一致性提示，无矛盾时返回空列表
     */
    public List<String> check(List<Sheet> sheets) {
        if (sheets == null || sheets.size() < 2) {
            return List.of();
        }
        // 按文件分组：一致性只在同一个文件内部才有意义
        Map<String, List<Sheet>> byFile = new LinkedHashMap<>();
        for (Sheet s : sheets) {
            if (s.absolutePath() == null || s.columns() == null || s.columns().isEmpty()) {
                continue;
            }
            byFile.computeIfAbsent(s.absolutePath(), k -> new ArrayList<>()).add(s);
        }

        Set<String> warnings = new LinkedHashSet<>();
        for (List<Sheet> fileSheets : byFile.values()) {
            if (warnings.size() >= MAX_WARNINGS) {
                break;
            }
            if (fileSheets.size() < 2) {
                continue;
            }
            warnings.addAll(checkOneFile(fileSheets));
        }
        List<String> out = new ArrayList<>(warnings);
        if (out.size() > MAX_WARNINGS) {
            out = out.subList(0, MAX_WARNINGS);
        }
        return out;
    }

    private List<String> checkOneFile(List<Sheet> fileSheets) {
        List<String> out = new ArrayList<>();
        for (Sheet summary : fileSheets) {
            Long summaryRows = countRows(summary);
            if (summaryRows == null || summaryRows <= 0) {
                continue;
            }
            for (Sheet detail : fileSheets) {
                if (detail == summary) {
                    continue;
                }
                Long detailRows = countRows(detail);
                if (detailRows == null || detailRows < summaryRows * DETAIL_RATIO) {
                    // 行数接近的两张 sheet 更像「两种口径的明细」，不做汇总/明细的对比
                    continue;
                }
                String warning = inspect(summary, detail);
                if (warning != null && !out.contains(warning)) {
                    out.add(warning);
                }
            }
        }
        return out;
    }

    /**
     * 比对一对「汇总候选 / 明细」。返回 null 表示没发现问题，或问题不可校验。
     */
    private String inspect(Sheet summary, Sheet detail) {
        List<String> common = new ArrayList<>(summary.textColumns());
        common.retainAll(detail.textColumns());
        if (common.isEmpty()) {
            return null;
        }
        // 取第一个共同文本列当分组维度：多列组成的复合分组会让比对复杂到不可解释，
        // 而实际上「汇总按哪一列分组」看第一个共同列就够识别出矛盾了。
        String group = common.get(0);

        for (Column value : summary.columns()) {
            Semantics semantics = semantics(value.name());
            if (semantics == null) {
                continue;
            }
            String detailExpr;
            if (semantics == Semantics.COUNT) {
                detailExpr = "COUNT(*)";
            } else {
                Column same = detail.columns().stream()
                        .filter(c -> c.name().equals(value.name()) && isNumeric(c.type()))
                        .findFirst().orElse(null);
                if (same == null) {
                    // 明细里没有同名列，无法验证这条汇总数字是怎么来的——不猜
                    continue;
                }
                detailExpr = "SUM(TRY_CAST(" + quote(same.name()) + " AS DOUBLE))";
            }

            Map<String, Double> summaryValues = groupedValues(summary, group, value, semantics);
            if (summaryValues == null || summaryValues.isEmpty()) {
                continue;
            }
            Map<String, Double> detailValues = groupedAggregate(detail, group, detailExpr);
            if (detailValues.isEmpty()) {
                continue;
            }

            int compared = 0;
            int mismatched = 0;
            // 差异行先全收，最后按差距从大到小取前几条：用户最该先看的是差得最多的那一项，
            // 而不是 GROUP BY 恰好吐出来的前三个（顺序不稳定，每次跑批都不一样）
            List<Diff> diffs = new ArrayList<>();
            for (Map.Entry<String, Double> e : summaryValues.entrySet()) {
                Double actual = detailValues.get(e.getKey());
                if (actual == null) {
                    continue;
                }
                compared++;
                if (differs(e.getValue(), actual, semantics)) {
                    mismatched++;
                    diffs.add(new Diff(e.getKey(), e.getValue(), actual));
                }
            }
            if (compared == 0) {
                continue;
            }
            // 计数类：任何一格不等都是硬矛盾；金额类：过半不等才报，单格差异可能只是精度
            boolean report = semantics == Semantics.COUNT
                    ? mismatched >= 1
                    : mismatched * 2 >= compared;
            if (!report) {
                continue;
            }
            diffs.sort(Comparator.comparingDouble((Diff d) -> -d.gap()));
            List<String> samples = new ArrayList<>();
            for (Diff d : diffs) {
                if (samples.size() >= MAX_DIFF_SAMPLES) {
                    break;
                }
                samples.add(d.key() + " 汇总 " + format(d.summary()) + " / 明细 " + format(d.detail()));
            }
            StringBuilder sb = new StringBuilder();
            sb.append('「').append(summary.fileName()).append('」')
                    .append("的 sheet「").append(summary.sheetName())
                    .append("」与「").append(detail.sheetName()).append("」数字对不上：")
                    .append(String.join("；", samples));
            if (mismatched > samples.size()) {
                sb.append("，共 ").append(mismatched).append(" 项不一致");
            }
            sb.append("。两张表不是按同一份明细统计的");
            return sb.toString();
        }
        return null;
    }

    /**
     * 汇总候选的值：按分组取数值列。
     * 同一分组出现多行时返回 null —— 那种表是「多维明细」而不是汇总，套不上这套比对。
     */
    private Map<String, Double> groupedValues(Sheet sheet, String group, Column value, Semantics semantics) {
        String sql = "SELECT CAST(" + quote(group) + " AS VARCHAR) AS k, "
                + "SUM(TRY_CAST(" + quote(value.name()) + " AS DOUBLE)) AS v, COUNT(*) AS c"
                + " FROM " + source(sheet) + " GROUP BY 1";
        Map<String, Double> out = new LinkedHashMap<>();
        try {
            boolean[] duplicated = {false};
            jdbc.query(sql, rs -> {
                if (rs.getLong("c") > 1) {
                    duplicated[0] = true;
                }
                double v = rs.getDouble("v");
                if (!rs.wasNull()) {
                    out.put(rs.getString("k"), v);
                }
            });
            if (duplicated[0]) {
                log.debug("[consistency] 汇总候选的分组不唯一，跳过比对：file={}, sheet={}, col={}",
                        sheet.fileName(), sheet.sheetName(), group);
                return null;
            }
        } catch (Exception e) {
            log.debug("[consistency] 读取汇总候选失败，跳过：sheet={}, err={}", sheet.sheetName(), e.getMessage());
            return null;
        }
        return out;
    }

    /** 明细侧按同一分组做聚合（COUNT(*) 或 SUM(同名列)） */
    private Map<String, Double> groupedAggregate(Sheet sheet, String group, String valueExpr) {
        String sql = "SELECT CAST(" + quote(group) + " AS VARCHAR) AS k, " + valueExpr + " AS v"
                + " FROM " + source(sheet) + " GROUP BY 1";
        Map<String, Double> out = new LinkedHashMap<>();
        try {
            jdbc.query(sql, rs -> {
                double v = rs.getDouble("v");
                if (!rs.wasNull()) {
                    out.put(rs.getString("k"), v);
                }
            });
        } catch (Exception e) {
            log.debug("[consistency] 读取明细聚合失败，跳过：sheet={}, err={}", sheet.sheetName(), e.getMessage());
            return Map.of();
        }
        return out;
    }

    private Long countRows(Sheet sheet) {
        try {
            List<Long> rows = jdbc.query("SELECT COUNT(*) FROM " + source(sheet),
                    (rs, n) -> rs.getLong(1));
            return rows.isEmpty() ? null : rows.get(0);
        } catch (Exception e) {
            log.debug("[consistency] 统计行数失败，跳过：sheet={}, err={}", sheet.sheetName(), e.getMessage());
            return null;
        }
    }

    /** read_xlsx 表达式：路径与 sheet 都按 SQL 字面量转义 */
    private String source(Sheet sheet) {
        String path = sheet.absolutePath().replace('\\', '/').replace("'", "''");
        String name = sheet.sheetName() == null ? "" : sheet.sheetName().replace("'", "''");
        return name.isEmpty()
                ? "read_xlsx('" + path + "')"
                : "read_xlsx('" + path + "', sheet = '" + name + "')";
    }

    private static String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    private static Semantics semantics(String column) {
        String name = column == null ? "" : column.toLowerCase(Locale.ROOT);
        for (String word : SUM_WORDS) {
            if (name.contains(word)) {
                return Semantics.SUM;
            }
        }
        for (String word : COUNT_WORDS) {
            if (name.contains(word)) {
                return Semantics.COUNT;
            }
        }
        return null;
    }

    private static boolean differs(double summary, double detail, Semantics semantics) {
        if (semantics == Semantics.COUNT) {
            // 计数必须完全相等；11 与 10 的差别是硬矛盾，不存在精度问题
            return Math.abs(summary - detail) > 1e-6;
        }
        double max = Math.max(Math.abs(summary), Math.abs(detail));
        return Math.abs(summary - detail) > max * SUM_TOLERANCE;
    }

    /** 整数不带小数点，小数最多两位——提示里出现的数字要和用户看到的表一致 */
    private static String format(double v) {
        if (Math.abs(v - Math.rint(v)) < 1e-9) {
            return String.valueOf((long) Math.rint(v));
        }
        return String.format(Locale.ROOT, "%.2f", v);
    }

    private static boolean isText(String type) {
        return type != null && type.toUpperCase(Locale.ROOT).startsWith("VARCHAR");
    }

    private static boolean isNumeric(String type) {
        if (type == null) {
            return false;
        }
        String t = type.toUpperCase(Locale.ROOT);
        return t.startsWith("BIGINT") || t.startsWith("INTEGER") || t.startsWith("SMALLINT")
                || t.startsWith("TINYINT") || t.startsWith("HUGEINT") || t.startsWith("DOUBLE")
                || t.startsWith("FLOAT") || t.startsWith("REAL") || t.startsWith("DECIMAL")
                || t.startsWith("NUMERIC");
    }
}
