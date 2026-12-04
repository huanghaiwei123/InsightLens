package com.gdou.agent.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 评测集里的一道题。字段与 eval_set.jsonl 一一对应，snake_case 必须显式映射
 * （Jackson 默认按字段名精确匹配，漏写 @JsonProperty 会静默得到全 null）。
 *
 * gold_sql 里允许写 {{WS}} 占位符，由跑批器替换成当前工作区绝对路径，
 * 这样评测集不绑定某台机器的目录结构。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EvalCase(
        @JsonProperty("id") String id,
        @JsonProperty("difficulty") String difficulty,
        @JsonProperty("question") String question,
        @JsonProperty("category_id") Integer categoryId,
        @JsonProperty("gold_sql") String goldSql,
        @JsonProperty("notes") String notes
) {}
