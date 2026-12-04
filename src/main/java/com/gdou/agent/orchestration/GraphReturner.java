package com.gdou.agent.orchestration;

import lombok.Data;

/**
 * 用于GraphRunner里面作为返回的类型
 *
 * 除回答本身外，额外带出本轮的关键中间结果（SQL、判定、行数）：
 * 前端要能展示「这次到底查了什么」（可解释性），评测跑批要拿它跟 gold SQL 比对。
 * 不给这三个字段，调用方只能去解析 trace 或日志，属于把内核细节外泄给外围。
 */
@Data
public  class GraphReturner {
    private  String questionToUser;
    private  String answer;
    /** 本轮实际执行的 SQL；澄清中断时为空 */
    private String sql;
    /** judge 的判定：ok / off_target / empty / error */
    private String verdict;
    /** 执行结果行数 */
    private Integer rowCount;
    public GraphReturner() {
    }
    private GraphReturner(String questionToUser, String answer, String sql, String verdict, Integer rowCount) {
        this.questionToUser = questionToUser;
        this.answer = answer;
        this.sql = sql;
        this.verdict = verdict;
        this.rowCount = rowCount;
    }

    public static Builder builder(){
        return new Builder();
    }

    /**
     * Builder内部类
     * 用于建造者模式
     */
     public  static class Builder{
         private String questionToUser;
         private String answer;
         private String sql;
         private String verdict;
         private Integer rowCount;
         private Builder() {}
         public Builder questionToUser(String questionToUser){
            this.questionToUser = questionToUser;
             return this;
         }
         public Builder answer(String answer){
             this.answer = answer;
             return this;
         }
         public Builder sql(String sql){
             this.sql = sql;
             return this;
         }
         public Builder verdict(String verdict){
             this.verdict = verdict;
             return this;
         }
         public Builder rowCount(Integer rowCount){
             this.rowCount = rowCount;
             return this;
         }
         public GraphReturner build(){
             return new GraphReturner(questionToUser, answer, sql, verdict, rowCount);
         }
     }
}
