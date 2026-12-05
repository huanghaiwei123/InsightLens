package com.gdou.agent.orchestration;

import lombok.Data;
import java.io.Serializable;
import java.util.List;

/**
 * 分析状态实体类 (AnalysisState)
 */
@Data
public class AnalysisState implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 用户原始问题 */
    private String question;

    /** 澄清后的问题（补全时间范围、指标口径、维度） */
    private String clarifiedQuestion;

    /** 口径假设（如「GMV 不含退款」），最终答案必须回显给用户 */
    private String[] assumptions;

    /** clarify 的路由信号：true 表示必须打断用户，本轮不再往下走 */
    private Boolean needClarify;

    /** needClarify=true 时抛给用户的那句话；否则为 null */
    private String questionToUser;

    /**
     * 系统表清单：schema_retrieve 固定下发 7 张系统表，拼进 SQL 生成提示词，
     * 并在 SqlGuardNode 构成表名白名单。用户 Excel 不进这里，模型只能用 read_xlsx 读路径。
     */
    private List<String> candidateTables;

    /** 系统表 DDL + 表注释，拼进提示词 */
    private String tableSchemas;

    /**
     * 本分类下允许模型读取的 Excel 清单（路径 + sheet + 列结构），拼进 SQL 生成提示词。
     * 路径是「相对 workspace 的 file_path → 绝对路径」规范化后的正斜杠形式。
     */
    private String fileCatalog;

    /**
     * 与 fileCatalog 对应的绝对路径白名单，SqlGuardNode 校验 read_xlsx 的第一个参数。
     * 只放本分类、status=success、非 eval:// 伪路径的真实文件，模型读清单外的文件一律拒绝。
     */
    private java.util.List<String> allowedFilePaths;

    /**
     * 数据可用性判断：sufficient / partial / insufficient。
     * 由 schema_retrieve 在拿到真实列结构后调用模型判定；只作为信息往下传，
     * 不参与路由——判定偏严时若直接拦断链路，会重演「judge 死循环」。
     */
    private String dataSufficiency;

    /** 模型列出的缺失项（缺哪一列、哪个维度、哪种口径），供 SQL 生成与最终回答共用；可为空 */
    private String[] dataLimitations;

    /**
     * 建议的查询路径：读哪个文件 / 哪些列 / 如何计算。
     * 注入 sql_generate，让它带着「要查什么」去写 SQL，而不是只看到一堆列名自己猜。
     */
    private String queryPlan;

    /** 面向用户的局限说明（judge 生成最终回答时使用）；无局限时为 null */
    private String dataLimitationNote;

    /**
     * 用户上传数据自身的矛盾提示（同一文件里汇总 sheet 与明细 sheet 数字不一致）。
     * 由 schema_retrieve 用纯代码体检得出，不改数据、不参与路由；summarize 在「本轮真的读了
     * 这张文件」时把它追加到回答末尾。数据是用户的，系统不替用户判断谁对，只负责如实说出来。
     */
    private java.util.List<String> dataWarnings;

    /** 当前生成的 SQL */
    private String sql;

    /** 一句话说明这条 SQL 想回答什么 */
    private String sqlExplain;

    /** 安全校验结论：仅 pass / reject 两个值；拒绝原因见 error */
    private String validationResult;

    /** 执行结果集（最多 200 行） */
    private List<Object> resultRows;

    /** 结果行数 */
    private Integer rowCount;

    /** 执行错误信息（SQL 语法 / 超时 / 空结果） */
    private String error;

    /** SQL 修正次数，硬上限 2 */
    private Integer retryCount=0;

    /** 判定结论：ok / empty / error / off_target */
    private String verdict;

    /** 最终结论 */
    private String answer;

    /** 图表地址（可选） */
    private String chartUrl;

}