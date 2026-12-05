package com.gdou.agent.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gdou.agent.infra.holder.SessionHolder;
import com.gdou.agent.infra.stream.NoOpStreamSink;
import com.gdou.agent.orchestration.GraphReturner;
import com.gdou.agent.orchestration.GraphRunner;
import com.gdou.agent.orchestration.RunContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 评测跑批：把评测集逐题喂进七节点链路，用 execution_match 打分并落库。
 *
 * 三条设计约束（与 data-agent/eval/README.md 的方法学一致）：
 * 1. 比结果不比 SQL 文本 —— 见 {@link ResultMatcher}。
 * 2. 一次跑批一条 evaluation_run、一题一条 eval_case_result，能回答
 *    「这次准确率多少」和「哪题挂了、为什么挂」两个不同问题。
 * 3. 单题异常不中断整批：捕获后记 error 继续，否则一条超时会让整批作废。
 *
 * 串行执行而不是并发：Hikari 池大小是 1（DuckDB 单写者），并发反而互相等锁；
 * 而且评测关心的是可复现，不是吞吐。
 */
@Slf4j
@Service
public class EvalRunnerService {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private GraphRunner runner;

    @Autowired
    private ObjectMapper objectMapper;

    /** 与 SchemaRetrieveNode 同一个属性：gold SQL 里的 {{WS}} 换成它 */
    @Value("${agent.workspace}")
    private String workSpace;

    /** 评测集路径，留空则用 jar 内置的 eval/eval_set.jsonl */
    @Value("${agent.eval.set-path:}")
    private String setPath;

    /**
     * 判定口径：是否允许多返回列。
     * 默认 true（多给一列对用户是净收益），判定走「按列名投影后再比」；
     * 设成 false 回到严格口径（列数必须相等），用于两组数字对照，别把它当成开关随意拨 ——
     * 报数时必须写明这一批用的是哪种口径。
     */
    @Value("${agent.eval.allow-extra-columns:true}")
    private boolean allowExtraColumns;

    @Value("${insightlens.llm.provider:openai}")
    private String provider;

    @Value("${spring.ai.openai.chat.options.model:unknown}")
    private String openaiModel;

    @Value("${spring.ai.deepseek.chat.options.model:deepseek-chat}")
    private String deepseekModel;

    /**
     * 跑完整评测集。返回本次汇总，同时已写入 evaluation_run / eval_case_result。
     * 不加 @Transactional：DuckDB 单连接下长事务会把 trace 落库一起拖死，
     * 而评测结果本来就允许「跑到一半中断，已跑的部分算数」。
     */
    public Map<String, Object> runAll() {
        List<EvalCase> cases = loadCases();
        String ws = Path.of(workSpace).toAbsolutePath().normalize().toString().replace('\\', '/');
        String model = ("deepseek".equalsIgnoreCase(provider) ? deepseekModel : openaiModel)
                + "@" + provider;

        Integer runId = jdbc.queryForObject(
                "insert into evaluation_run(created_at, model, total_cases, pass_count, fail_count, accuracy)"
                        + " values (now(), ?, ?, 0, 0, 0) returning id",
                Integer.class, model, cases.size());
        log.info("[eval] >>> 开始跑批 runId={}, 题数={}, set={}", runId, cases.size(),
                setPath == null || setPath.isBlank() ? "classpath:eval/eval_set.jsonl" : setPath);

        int pass = 0;
        int hallucination = 0;
        List<Double> latencies = new ArrayList<>();
        List<Map<String, Object>> details = new ArrayList<>();

        for (EvalCase c : cases) {
            long start = System.currentTimeMillis();
            String generatedSql = "";
            String errorType = "";
            String goldSql = (c.goldSql() == null ? "" : c.goldSql()).replace("{{WS}}", ws);
            ResultMatcher.Outcome outcome;
            GraphReturner ret = null;
            try {
                SessionHolder.setCategory(c.categoryId());
                ret = runner.run(c.question(), new RunContext("eval-" + runId + "-" + c.id(), new NoOpStreamSink()));
                generatedSql = ret == null || ret.getSql() == null ? "" : ret.getSql();
                if (ret != null && ret.getQuestionToUser() != null && ret.getAnswer() == null) {
                    // 澄清中断：模型选择反问而不是作答，评测里算未答对
                    outcome = new ResultMatcher.Outcome(false, "clarify", "模型要求澄清：" + ret.getQuestionToUser());
                } else if (generatedSql.isBlank()) {
                    outcome = new ResultMatcher.Outcome(false, "no_sql", "本轮没有产出可执行 SQL");
                } else {
                    outcome = matchSql(goldSql, generatedSql);
                }
            } catch (Exception e) {
                outcome = new ResultMatcher.Outcome(false, "runtime_error",
                        e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage()));
                log.warn("[eval] 题目 {} 执行异常：{}", c.id(), outcome.detail());
            } finally {
                SessionHolder.remove();
            }
            long cost = System.currentTimeMillis() - start;

            boolean matched = outcome.match();
            if (matched) {
                pass++;
            }
            // 编造数字：判错且模型仍给出了含数字的结论（SQL 都跑不通却报数），才算幻觉
            boolean hallucinated = isHallucination(outcome, ret, generatedSql);
            if (hallucinated) {
                hallucination++;
            }
            latencies.add((double) cost);
            errorType = outcome.errorType() == null ? "" : outcome.errorType();

            jdbc.update("insert into eval_case_result(run_id, case_id, question, difficulty, generated_sql,"
                            + " gold_sql, execution_match, is_hallucination, write_op_blocked, latency_ms, error_type)"
                            + " values (?,?,?,?,?,?,?,?,?,?,?)",
                    runId, c.id(), c.question(), nz(c.difficulty()), generatedSql, goldSql,
                    matched, hallucinated, false, (double) cost, errorType);

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", c.id());
            row.put("difficulty", c.difficulty());
            row.put("match", matched);
            row.put("errorType", errorType);
            row.put("latencyMs", cost);
            row.put("detail", outcome.detail());
            row.put("sql", generatedSql);
            details.add(row);
            log.info("[eval] {} {} {}ms {}", c.id(), matched ? "PASS" : "FAIL",
                    cost, errorType.isEmpty() ? "" : errorType + " | " + outcome.detail());
        }

        double accuracy = cases.isEmpty() ? 0 : (double) pass / cases.size();
        double avg = latencies.stream().mapToDouble(Double::doubleValue).average().orElse(0);
        double p95 = percentile(latencies, 0.95);

        jdbc.update("update evaluation_run set total_cases=?, pass_count=?, fail_count=?, accuracy=?,"
                        + " hallucination_count=?, write_op_blocked_count=0, avg_latency_ms=?, p95_latency_ms=?"
                        + " where id=?",
                cases.size(), pass, cases.size() - pass, accuracy, hallucination, avg, p95, runId);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("runId", runId);
        summary.put("model", model);
        summary.put("total", cases.size());
        summary.put("pass", pass);
        summary.put("accuracy", Math.round(accuracy * 1000) / 10.0 + "%");
        summary.put("hallucination", hallucination);
        summary.put("avgLatencyMs", Math.round(avg));
        summary.put("p95LatencyMs", Math.round(p95));
        summary.put("cases", details);
        log.info("[eval] <<< 完成 runId={}, {}/{} = {}%, 幻觉={}, avg={}ms, p95={}ms",
                runId, pass, cases.size(), Math.round(accuracy * 100), hallucination, Math.round(avg), Math.round(p95));
        return summary;
    }

    /**
     * 幻觉：没有数据支撑却报出了具体数值。
     *
     * 「判错」不等于「幻觉」。value_mismatch / row_order / column_mismatch 这类是
     * SQL 跑通了但算错，数字来自真实结果集，属于能力不足；只有「没产出 SQL / 执行失败 /
     * 查到 0 行」时还给出具体数字，才是编造。两类混在一起会让幻觉计数虚高，
     * 把「查询逻辑写错」误报成「模型瞎编」，掩盖真正该修的问题。
     *
     * 反问（clarify）不计：模型要求澄清是合规行为，不是作答。
     */
    static boolean isHallucination(ResultMatcher.Outcome outcome, GraphReturner ret, String generatedSql) {
        if (ret == null || outcome.match()) {
            return false;
        }
        String answer = ret.getAnswer();
        if (answer == null || !answer.matches("(?s).*\\d.*")) {
            return false; // 没作答，或结论里没有具体数字，谈不上编造
        }
        if ("clarify".equals(outcome.errorType())) {
            return false;
        }
        return generatedSql == null || generatedSql.isBlank()
                || "no_sql".equals(outcome.errorType())
                || "runtime_error".equals(outcome.errorType())
                || ret.getRowCount() == null
                || ret.getRowCount() == 0;
    }

    /** 两条 SQL 各自执行，比较结果集；任一侧报错都归为 error 而不是 value_mismatch */
    private ResultMatcher.Outcome matchSql(String goldSql, String generatedSql) {
        List<Map<String, Object>> goldRows;
        try {
            goldRows = jdbc.queryForList(goldSql);
        } catch (Exception e) {
            return new ResultMatcher.Outcome(false, "gold_sql_broken", "gold SQL 本身跑不通：" + e.getMessage());
        }
        List<Map<String, Object>> actualRows;
        try {
            actualRows = jdbc.queryForList(generatedSql);
        } catch (Exception e) {
            return new ResultMatcher.Outcome(false, "runtime_error", "生成 SQL 执行失败：" + e.getMessage());
        }
        boolean ordered = goldSql.toLowerCase(Locale.ROOT).contains("order by");
        return ResultMatcher.compare(goldRows, actualRows, ordered, allowExtraColumns);
    }

    private List<EvalCase> loadCases() {
        String text;
        if (setPath != null && !setPath.isBlank()) {
            try {
                text = Files.readString(Path.of(setPath), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalStateException("评测集读取失败：" + setPath, e);
            }
        } else {
            try (InputStream in = new ClassPathResource("eval/eval_set.jsonl").getInputStream()) {
                text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalStateException("classpath 下没有 eval/eval_set.jsonl", e);
            }
        }
        List<EvalCase> cases = new ArrayList<>();
        for (String line : text.split("\\R")) {
            if (line.isBlank() || line.trim().startsWith("//")) {
                continue;
            }
            try {
                cases.add(objectMapper.readValue(line, EvalCase.class));
            } catch (Exception e) {
                throw new IllegalStateException("评测集第 " + (cases.size() + 1) + " 行解析失败：" + line, e);
            }
        }
        return cases;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static double percentile(List<Double> values, double p) {
        if (values.isEmpty()) {
            return 0;
        }
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Comparator.naturalOrder());
        int idx = (int) Math.ceil(p * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(idx, sorted.size() - 1)));
    }
}
