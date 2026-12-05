package com.gdou.agent.orchestration.node.impl;

import com.gdou.agent.orchestration.AnalysisState;
import com.gdou.agent.orchestration.RunContext;
import com.gdou.agent.orchestration.node.Node;
import com.gdou.agent.orchestration.node.NodeName;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * ⑦ 收口节点：零模型调用，只做两件事——保证一定有一句话给用户；
 * 以及把「用户数据自身矛盾」的提示追加到回答末尾。
 *
 * 为什么提示放在这里而不是交给 judge 写：judge 的输出是模型生成的，写不写、写成什么样全凭自觉，
 * 同一份数据可能这次提、下次不提。而这类提示必须稳定出现——用户要据此决定要不要复核数字，
 * 漏掉一次的代价是一次错误的经营决策。所以用代码做确定性追加。
 *
 * 只在「本轮真的读了那张有矛盾的文件」时才提示：SQL 里出现的文件路径命中提示中的文件名才追加，
 * 避免用户问别的问题时被同一份文件的旧问题反复打扰。
 */
@Slf4j
@Service(NodeName.SUMMARIZE)
public class SummarizeNode implements Node {

    /** 一次最多追加几条：提示是提醒，不是报告 */
    private static final int MAX_APPENDED_WARNINGS = 2;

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
        String caveat = dataCaveat(state);
        if (caveat != null) {
            answer = answer + "\n\n" + caveat;
            log.info("[summarize] 已追加用户数据提示：{}", caveat);
        }
        state.setAnswer(answer);
        log.info("[summarize] <<< 收口输出 answer={}", answer);
    }

    /**
     * 组装数据提示。返回 null 表示本次不该提示——没有体检结果、本轮没跑 SQL，
     * 或者 SQL 读的文件都不在提示名单里。
     */
    private String dataCaveat(AnalysisState state) {
        List<String> warnings = state.getDataWarnings();
        if (warnings == null || warnings.isEmpty()) {
            return null;
        }
        String sql = state.getSql();
        if (sql == null || sql.isBlank()) {
            // 没执行查询（澄清中断 / 修正耗尽），没有数字可被误读，不必提示
            return null;
        }
        List<String> hit = new ArrayList<>();
        for (String warning : warnings) {
            String fileName = warningFileName(warning);
            if (fileName != null && sql.contains(fileName) && hit.size() < MAX_APPENDED_WARNINGS) {
                hit.add(warning);
            }
        }
        if (hit.isEmpty()) {
            return null;
        }
        return "数据提示：" + String.join("；", hit)
                + "。上面的数字是按本次查询实际读取的那张表算出来的；"
                + "如果两张表本该给出同一个数，请核对原始文件，必要时重新上传后再问一次。";
    }

    /**
     * 从提示文本里取文件名。一致性问题由 {@code SheetConsistencyChecker} 生成，固定以
     * 「文件名」开头，这里按该约定解析；格式不符时返回 null（宁可不提示，也不误提示）。
     */
    private String warningFileName(String warning) {
        if (warning == null) {
            return null;
        }
        int start = warning.indexOf('「');
        int end = warning.indexOf('」');
        if (start < 0 || end <= start + 1) {
            return null;
        }
        return warning.substring(start + 1, end);
    }
}
