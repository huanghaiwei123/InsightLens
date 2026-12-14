package com.gdou.agent.infra.duckdb;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.Connection;
import java.sql.DriverManager;

import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 只覆盖「扩展已存在」这条主路径：真实下载/复制行为依赖本机 ~/.duckdb，
 * 放在单测里会变成环境依赖，改为在打包后手工验证（见 commit 说明）。
 */
class DuckDbExcelTest {

    private Connection conn;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() throws Exception {
        conn = DriverManager.getConnection("jdbc:duckdb:");
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(conn, true));
    }

    @AfterEach
    void tearDown() throws Exception {
        if (conn != null) {
            conn.close();
        }
    }

    @Test
    @DisplayName("扩展已安装时直接通过，不需要安装包副本")
    void loadsWhenAlreadyInstalled() {
        assertThatCode(() -> DuckDbExcel.ensureLoaded(jdbc, null)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("重复调用不报错：启动重试与多节点共用同一连接时会出现")
    void isIdempotent() {
        DuckDbExcel.ensureLoaded(jdbc, null);
        assertThatCode(() -> DuckDbExcel.ensureLoaded(jdbc, null)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("安装包里没有副本时不影响已装好的环境")
    void ignoresMissingBundledDir() {
        assertThatCode(() -> DuckDbExcel.ensureLoaded(jdbc, "不存在的目录")).doesNotThrowAnyException();
    }
}
