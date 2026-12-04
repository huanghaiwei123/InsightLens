package com.gdou.agent.eval;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 评测跑批入口。只在 -Dagent.eval.enabled=true 时装配：
 * 正常启动（尤其打包分发给用户）不该出现一个「跑 13 题、每题调一次大模型」的接口，
 * 那既是费用风险也是暴露面。
 *
 * 用法：
 *   java -jar ... --agent.eval.enabled=true
 *   curl -X POST http://127.0.0.1:8080/eval/run
 */
@RestController
@RequestMapping("/eval")
@ConditionalOnProperty(name = "agent.eval.enabled", havingValue = "true")
public class EvalController {

    @Autowired
    private EvalRunnerService evalRunnerService;

    @Autowired
    private JdbcTemplate jdbc;

    /** 同步执行整批（13 题约 3-5 分钟），返回汇总与逐题明细 */
    @PostMapping("/run")
    public Map<String, Object> run() {
        return evalRunnerService.runAll();
    }

    /** 历史跑批：用于版本间对比（改了哪段代码、正确率涨了还是跌了） */
    @GetMapping("/runs")
    public List<Map<String, Object>> runs() {
        return jdbc.queryForList(
                "select id, created_at, model, total_cases, pass_count, accuracy,"
                        + " hallucination_count, avg_latency_ms, p95_latency_ms"
                        + " from evaluation_run order by id desc limit 10");
    }

    /** 某次跑批的逐题明细，定位「哪题挂了」 */
    @GetMapping("/cases")
    public List<Map<String, Object>> cases(Integer runId) {
        return jdbc.queryForList(
                "select case_id, difficulty, execution_match, error_type, latency_ms, generated_sql"
                        + " from eval_case_result where run_id = ? order by case_id", runId);
    }
}
