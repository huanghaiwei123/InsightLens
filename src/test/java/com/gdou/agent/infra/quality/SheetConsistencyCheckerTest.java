package com.gdou.agent.infra.quality;

import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 用户数据一致性体检：同一文件里「汇总 sheet」与「明细 sheet」数字对不上时要报出来，
 * 但只在「确实可比」时报——不同量纲、行数接近、没有共同分组列都不许误报。
 */
class SheetConsistencyCheckerTest {

    private Connection duckConn;
    private JdbcTemplate jdbc;
    private SheetConsistencyChecker checker;
    private Path dir;

    @BeforeEach
    void setUp() throws Exception {
        dir = Files.createTempDirectory("consistency-test");
        duckConn = DriverManager.getConnection("jdbc:duckdb:");
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(duckConn, true));
        jdbc.execute("LOAD excel");
        checker = new SheetConsistencyChecker();
        ReflectionTestUtils.setField(checker, "jdbc", jdbc);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (duckConn != null) {
            duckConn.close();
        }
    }

    // ---------------- 构造测试用工作簿 ----------------

    /** 造一份两 sheet 的 xlsx：明细表 + 汇总表；全部写成文本单元格（真实用户表常见） */
    private Path workbook(String fileName, List<List<String>> detail, List<List<String>> summary) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            writeSheet(wb, "退款明细", detail);
            writeSheet(wb, "原因汇总", summary);
            Path file = dir.resolve(fileName);
            try (OutputStream out = Files.newOutputStream(file)) {
                wb.write(out);
            }
            return file;
        }
    }

    private void writeSheet(XSSFWorkbook wb, String name, List<List<String>> rows) {
        XSSFSheet sheet = wb.createSheet(name);
        for (int r = 0; r < rows.size(); r++) {
            var row = sheet.createRow(r);
            List<String> cells = rows.get(r);
            for (int c = 0; c < cells.size(); c++) {
                row.createCell(c).setCellValue(cells.get(c));
            }
        }
    }

    /** 明细：物流破损 10 行、发错货 8 行 */
    private List<List<String>> detailRows() {
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("退款原因", "退款金额"));
        for (int i = 0; i < 10; i++) {
            rows.add(List.of("物流破损", "100"));
        }
        for (int i = 0; i < 8; i++) {
            rows.add(List.of("发错货", "50"));
        }
        return rows;
    }

    private List<List<String>> summaryRows(String counts) {
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("退款原因", counts));
        rows.add(List.of("物流破损", "11"));
        rows.add(List.of("发错货", "11"));
        return rows;
    }

    /** 用 DESCRIBE 取真实列，和 schema 检索节点喂给质检的事实保持同一来源 */
    private SheetConsistencyChecker.Sheet sheet(Path file, String sheetName) {
        String path = file.toString().replace('\\', '/');
        List<SheetConsistencyChecker.Column> columns = jdbc.query(
                "DESCRIBE SELECT * FROM read_xlsx('" + path + "', sheet = '" + sheetName + "')",
                (rs, n) -> new SheetConsistencyChecker.Column(
                        rs.getString("column_name"), rs.getString("column_type")));
        return new SheetConsistencyChecker.Sheet(
                file.getFileName().toString(), path, sheetName, columns);
    }

    // ---------------- 用例 ----------------

    @Test
    @DisplayName("汇总与明细数字对不上：报出具体差异，点名两张 sheet")
    void reportsMismatch() throws Exception {
        Path file = workbook("退款.xlsx", detailRows(), summaryRows("笔数"));

        List<String> warnings = checker.check(List.of(sheet(file, "退款明细"), sheet(file, "原因汇总")));

        assertThat(warnings).hasSize(1);
        assertThat(warnings.get(0))
                .contains("退款.xlsx")
                .contains("原因汇总", "退款明细")
                // 两张表给的数与明细实际计数（10 / 8）不一致，必须逐个举出来
                .contains("物流破损 汇总 11 / 明细 10")
                .contains("发错货 汇总 11 / 明细 8")
                .contains("不是按同一份明细统计的");
    }

    @Test
    @DisplayName("汇总就是明细聚合出来的：不提示")
    void consistentMeansNoWarning() throws Exception {
        // 汇总值与明细实际计数一致（10 / 8）
        List<List<String>> summary = List.of(
                List.of("退款原因", "笔数"),
                List.of("物流破损", "10"),
                List.of("发错货", "8"));
        Path file = workbook("一致.xlsx", detailRows(), summary);

        assertThat(checker.check(List.of(sheet(file, "退款明细"), sheet(file, "原因汇总")))).isEmpty();
    }

    @Test
    @DisplayName("单 sheet 文件不可能有表间矛盾：直接不检查")
    void singleSheetNoWarning() throws Exception {
        Path file = workbook("单表.xlsx", detailRows(), summaryRows("笔数"));

        assertThat(checker.check(List.of(sheet(file, "退款明细")))).isEmpty();
    }

    @Test
    @DisplayName("金额列在明细里没有同名列：无从验证，宁可不报")
    void sumWithoutCounterpartSkipped() throws Exception {
        Path file = workbook("金额.xlsx", detailRows(), List.of(
                List.of("退款原因", "退款金额合计"),
                List.of("物流破损", "99999"),
                List.of("发错货", "88888")));

        assertThat(checker.check(List.of(sheet(file, "退款明细"), sheet(file, "原因汇总")))).isEmpty();
    }

    @Test
    @DisplayName("两张 sheet 行数接近：更像两种口径的明细，不做汇总/明细比对")
    void similarRowCountSkipped() throws Exception {
        // 汇总候选 9 行、明细 18 行，不满足 3 倍关系
        List<List<String>> summary = new ArrayList<>();
        summary.add(List.of("退款原因", "笔数"));
        for (int i = 0; i < 9; i++) {
            summary.add(List.of("原因" + i, "11"));
        }
        Path file = workbook("近似.xlsx", detailRows(), summary);

        assertThat(checker.check(List.of(sheet(file, "退款明细"), sheet(file, "原因汇总")))).isEmpty();
    }

    @Test
    @DisplayName("两张 sheet 没有同名文本列：没有可比的分组维度，不报")
    void noCommonGroupColumnSkipped() throws Exception {
        Path file = workbook("无共同列.xlsx", detailRows(), List.of(
                List.of("问题分类", "笔数"),
                List.of("破损", "11"),
                List.of("错发", "11")));

        assertThat(checker.check(List.of(sheet(file, "退款明细"), sheet(file, "原因汇总")))).isEmpty();
    }
}
