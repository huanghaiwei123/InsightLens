package com.gdou.agent.orchestration.node.impl;

import com.gdou.agent.orchestration.AnalysisState;
import com.gdou.agent.orchestration.RunContext;
import com.gdou.agent.orchestration.node.Node;
import com.gdou.agent.orchestration.node.NodeName;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ⑦ 收口节点：零模型调用，保证一定有一句话给用户，并在末尾注明数据来源。
 *
 * 为什么来源要用代码写：模型被要求「基于哪份数据」，可以说得很好，也可以整段不提；
 * 而用户一个分类下常有多个文件、每个文件又有多个 sheet，只看数字没法判断结论出自哪张表。
 * 所以这里从本轮真实执行的 SQL 里解析 read_xlsx(...)，到文件清单里查出文件名与 sheet 名，
 * 作为确定性尾注追加。
 *
 * 只报「数据从哪来」，不判断数据对不对：多 sheet 逐列比对是否一致需要一套持续膨胀的规则
 * （配对、语义、容差、合计行……），维护成本远高于收益，是否可信交给用户拿原始文件核对。
 */
@Slf4j
@Service(NodeName.SUMMARIZE)
public class SummarizeNode implements Node {

    /**
     * read_xlsx('路径') 或 read_xlsx('路径', sheet = '表名')。
     * SQL 字符串里的单引号按约定双写，所以路径与 sheet 名都按 '' 匹配、再还原成一个 '。
     */
    private static final Pattern XLSX_REF = Pattern.compile(
            "read_xlsx\\s*\\(\\s*'((?:[^']|'')*)'(?:\\s*,\\s*sheet\\s*=\\s*'((?:[^']|'')*)')?",
            Pattern.CASE_INSENSITIVE);

    /** 文件清单里每张 sheet 一段，段首是「- 文件：」 */
    private static final String CATALOG_BLOCK = "- 文件：";

    private static final String CATALOG_PATH = "  路径：";

    private static final String CATALOG_SHEET = "（sheet：";

    @Override
    public void apply(AnalysisState state, RunContext ctx) {
        boolean fallback = state.getAnswer() == null;
        String answer = fallback ? "大模型调用出错了，请稍后重试" : state.getAnswer();
        if (fallback) {
            // 兜底不是正常路径：按 traceId 上溯 judge / clarify 的日志定位为什么没有答案
            log.warn("[summarize] answer 为空，使用兜底文案；请上溯本 traceId 的节点日志");
            state.setAnswer(answer);
            return;
        }
        String source = dataSource(answer, state);
        if (source != null) {
            answer = answer + "\n\n" + source;
            log.info("[summarize] 已追加数据来源：{}", source);
        }
        state.setAnswer(answer);
        log.info("[summarize] <<< 收口输出 answer={}", answer);
    }

    /**
     * 从 SQL 里解析本轮读了哪些文件 / sheet，转成一句给用户看的来源说明。
     * 返回 null 表示不必追加：没读用户文件、或模型自己已经写清楚了。
     */
    private String dataSource(String answer, AnalysisState state) {
        String sql = state.getSql();
        if (sql == null || sql.isBlank()) {
            // 没执行查询（澄清中断 / 修正耗尽）就谈不上来源
            return null;
        }
        String catalog = state.getFileCatalog();
        Map<String, List<SheetRef>> byPath = (catalog == null || catalog.isBlank())
                ? Map.of() : parseCatalog(catalog);
        LinkedHashSet<String> labels = new LinkedHashSet<>();
        Matcher matcher = XLSX_REF.matcher(sql);
        while (matcher.find()) {
            String path = matcher.group(1).replace("''", "'");
            String sheet = matcher.group(2) == null ? "" : matcher.group(2).replace("''", "'");
            SheetRef ref = lookup(byPath.get(normalizePath(path)), sheet);
            if (ref != null) {
                labels.add(label(ref.fileName(), ref.sheetName()));
            } else {
                // 清单没对上（模型改了路径写法、分隔符或大小写）：退化成 SQL 里的物理文件名。
                // 名字不如清单里的上传名友好，但有来源总比静默丢失强，用户至少能定位到文件。
                String base = baseName(path);
                if (!base.isEmpty()) {
                    labels.add(label(base, sheet));
                    log.info("[summarize] 文件清单未命中，改用 SQL 路径末段作来源：{}", base);
                }
            }
        }
        if (labels.isEmpty()) {
            log.warn("[summarize] 未匹配到来源：catalog 段数={}, sql={}", byPath.size(), sql);
            return null;
        }
        for (String label : labels) {
            // 模型已经在回答里点过文件名，再加一行是重复；它自己写了就不管
            if (answer.contains(fileNameOf(label))) {
                log.info("[summarize] 回答已含文件名，不重复追加：{}", label);
                return null;
            }
        }
        return "数据来源：" + String.join("、", labels) + "。";
    }

    /** 统一分隔符与大小写再比对：Windows 路径大小写不敏感，模型也常把 / 写成 \ */
    private static String normalizePath(String p) {
        return p == null ? "" : p.trim().replace('\\', '/').toLowerCase(Locale.ROOT);
    }

    /** 取路径最后一段：SQL 里的绝对路径兜底成文件名 */
    private static String baseName(String path) {
        int at = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return at >= 0 ? path.substring(at + 1).trim() : path.trim();
    }

    /** 有 sheet 就带上，没传 sheet 时只说文件名 */
    private static String label(String fileName, String sheetName) {
        return sheetName == null || sheetName.isBlank()
                ? "「" + fileName + "」"
                : "「" + fileName + "」的 sheet「" + sheetName + "」";
    }

    /** 从「「文件名」的 sheet「表名」」里取文件名，只用于判断回答是否已提及 */
    private static String fileNameOf(String label) {
        int end = label.indexOf('」');
        return end > 1 ? label.substring(1, end) : label;
    }

    /**
     * 解析文件清单：每个「- 文件：」段带出所属路径与 sheet 名。
     * 同一路径会有多段（多 sheet 各一段），按路径分组并保留清单顺序。
     */
    private Map<String, List<SheetRef>> parseCatalog(String catalog) {
        Map<String, List<SheetRef>> out = new LinkedHashMap<>();
        for (String block : catalog.split("(?m)^" + Pattern.quote(CATALOG_BLOCK))) {
            if (block.isBlank()) {
                continue;
            }
            String head = firstLine(block);
            int sheetAt = head.indexOf(CATALOG_SHEET);
            if (sheetAt <= 0) {
                continue;
            }
            String fileName = head.substring(0, sheetAt).trim();
            int sheetEnd = head.indexOf('，', sheetAt);
            String sheetName = sheetEnd > sheetAt
                    ? head.substring(sheetAt + CATALOG_SHEET.length(), sheetEnd).trim()
                    : head.substring(sheetAt + CATALOG_SHEET.length()).replace("）", "").trim();
            String path = valueOf(block, CATALOG_PATH);
            if (path == null || fileName.isEmpty()) {
                continue;
            }
            out.computeIfAbsent(normalizePath(path), k -> new ArrayList<>()).add(new SheetRef(fileName, sheetName));
        }
        return out;
    }

    /**
     * 找到 SQL 引用的那张 sheet：指定了 sheet 就按名字找（Excel 表名大小写敏感，
     * 但模型偶尔会改大小写，所以再退一步忽略大小写）；没指定就是该文件的第一张，
     * 因为 DuckDB 的 read_xlsx 不传 sheet 时读的就是第一个工作表。
     */
    private SheetRef lookup(List<SheetRef> refs, String sheet) {
        if (refs == null || refs.isEmpty()) {
            return null;
        }
        if (sheet.isEmpty()) {
            return refs.get(0);
        }
        for (SheetRef ref : refs) {
            if (ref.sheetName().equals(sheet)) {
                return ref;
            }
        }
        for (SheetRef ref : refs) {
            if (ref.sheetName().equalsIgnoreCase(sheet)) {
                return ref;
            }
        }
        return null;
    }

    private static String firstLine(String block) {
        int nl = block.indexOf('\n');
        return (nl < 0 ? block : block.substring(0, nl)).trim();
    }

    private static String valueOf(String block, String key) {
        int at = block.indexOf(key);
        if (at < 0) {
            return null;
        }
        int from = at + key.length();
        int nl = block.indexOf('\n', from);
        String value = (nl < 0 ? block.substring(from) : block.substring(from, nl)).trim();
        return value.isEmpty() ? null : value;
    }

    /** 文件清单里的一张 sheet：用户看到的文件名 + Excel 里的工作表名 */
    private record SheetRef(String fileName, String sheetName) {}
}
