package com.gdou.agent.infra.duckdb;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;

/**
 * DuckDB excel 扩展的加载。
 *
 * <p>为什么不只是 {@code LOAD excel}：DuckDB 的自动安装只发生在「用到扩展函数时的隐式
 * autoload」上（{@code autoinstall_known_extensions=true} 时去扩展仓库拉取），显式
 * {@code LOAD} 不触发下载。2.0.0.0 实测：扩展目录为空时 {@code LOAD excel} 直接报
 * 「not found. Extension "excel" is an existing extension. Install it first using
 * "INSTALL excel"」，而同一目录下 {@code SELECT * FROM read_xlsx(...)} 会静默装好。
 * 我们启动时是显式 LOAD，所以必须有本地文件或显式 INSTALL。而 {@code read_xlsx} 全靠这个
 * 扩展，扩展缺失等于整个问数链路不可用。用户机器上又无法假设有网，所以按三级顺序兜底：
 *
 * <ol>
 *   <li>已经装过 -> 直接 LOAD；</li>
 *   <li>安装包自带了一份 -> 复制到 DuckDB 的扩展目录再 LOAD（离线可用）；</li>
 *   <li>联网 INSTALL 再 LOAD（兜住自带副本版本不匹配的情况）。</li>
 * </ol>
 *
 * <p>三级都失败就抛出可读异常，让启动阶段明确失败，而不是等到第一次查 Excel 才报错。
 */
@Slf4j
public final class DuckDbExcel {

    private static final String EXTENSION = "excel";
    private static final String EXT_FILE = "excel.duckdb_extension";
    private static final String EXT_INFO = "excel.duckdb_extension.info";

    private DuckDbExcel() {
    }

    /**
     * @param bundledDir 安装包内附带的扩展目录，可为空（开发态没有）
     */
    public static void ensureLoaded(JdbcTemplate jdbc, String bundledDir) {
        String reason = tryLoad(jdbc);
        if (reason == null) {
            return;
        }
        log.info("[duckdb] excel 扩展未安装，开始兜底：{}", firstLine(reason));

        String copied = copyBundled(jdbc, bundledDir);
        if (copied != null && tryLoad(jdbc) == null) {
            log.info("[duckdb] excel 扩展已从安装包安装到 {}", copied);
            return;
        }

        String installError = tryInstall(jdbc);
        if (installError == null && tryLoad(jdbc) == null) {
            log.info("[duckdb] excel 扩展已联网安装");
            return;
        }

        throw new IllegalStateException(
                "缺少 DuckDB 的 excel 扩展，无法读取 Excel 文件，问答功能不可用。\n"
                        + "已尝试：安装包自带副本（" + (bundledDir == null ? "无" : bundledDir) + "）与联网安装，均失败。\n"
                        + "处理办法：联网后重启应用；或手动把 " + EXT_FILE + " 放到 "
                        + targetDir(jdbc) + " 下。\n"
                        + "DuckDB 报错：" + firstLine(reason)
                        + (installError == null ? "" : "\n联网安装报错：" + firstLine(installError)));
    }

    private static String tryLoad(JdbcTemplate jdbc) {
        try {
            jdbc.execute("LOAD " + EXTENSION);
            return null;
        } catch (Exception e) {
            return e.getMessage();
        }
    }

    private static String tryInstall(JdbcTemplate jdbc) {
        try {
            jdbc.execute("INSTALL " + EXTENSION);
            return null;
        } catch (Exception e) {
            return e.getMessage();
        }
    }

    /**
     * 把安装包自带的扩展复制到 DuckDB 自己会去查的目录。
     * 目录按运行时版本与平台命名，硬编码会在 DuckDB 升级后失效，所以现查 PRAGMA。
     *
     * @return 复制到的绝对路径；没有自带副本或复制失败返回 null
     */
    private static String copyBundled(JdbcTemplate jdbc, String bundledDir) {
        if (bundledDir == null || bundledDir.isBlank()) {
            return null;
        }
        Path src = Path.of(bundledDir, EXT_FILE);
        if (!Files.isRegularFile(src)) {
            log.warn("[duckdb] 安装包内没有 excel 扩展：{}", src);
            return null;
        }
        try {
            Path dir = targetDir(jdbc);
            Files.createDirectories(dir);
            Files.copy(src, dir.resolve(EXT_FILE), StandardCopyOption.REPLACE_EXISTING);
            Path info = src.resolveSibling(EXT_INFO);
            if (Files.isRegularFile(info)) {
                Files.copy(info, dir.resolve(EXT_INFO), StandardCopyOption.REPLACE_EXISTING);
            }
            return dir.toString();
        } catch (IOException | RuntimeException e) {
            log.warn("[duckdb] 复制 excel 扩展失败：{}", e.getMessage());
            return null;
        }
    }

    private static Path targetDir(JdbcTemplate jdbc) {
        String version = pragma(jdbc, "PRAGMA version", "library_version");
        String platform = pragma(jdbc, "PRAGMA platform", "platform");
        if (version == null || platform == null) {
            // 取不到就按 2.0.0 / windows_amd64 兜底，与 pom 里的 duckdb_jdbc 版本一致
            version = version == null ? "v2.0.0" : version;
            platform = platform == null ? "windows_amd64" : platform;
        }
        return Path.of(userHome(), ".duckdb", "extensions", version, platform);
    }

    /**
     * DuckDB 是按 USERPROFILE 找 ~/.duckdb 的（实测：改 user.home 无效，改 USERPROFILE 生效），
     * 两者在少数环境下不一致，以 USERPROFILE 为准，否则文件会复制到 DuckDB 不看的地方。
     */
    private static String userHome() {
        String profile = System.getenv("USERPROFILE");
        return profile == null || profile.isBlank() ? System.getProperty("user.home") : profile;
    }

    private static String pragma(JdbcTemplate jdbc, String sql, String column) {
        if (jdbc == null) {
            return null;
        }
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(sql);
            if (rows.isEmpty()) {
                return null;
            }
            Object v = rows.get(0).get(column);
            return v == null ? null : v.toString();
        } catch (Exception e) {
            log.debug("[duckdb] 读取 {} 失败：{}", sql, e.getMessage());
            return null;
        }
    }

    private static String firstLine(String text) {
        if (text == null || text.isBlank()) {
            return "未知错误";
        }
        String[] lines = text.trim().split("\\R");
        return lines[0];
    }
}
