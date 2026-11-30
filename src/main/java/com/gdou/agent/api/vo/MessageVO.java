package com.gdou.agent.api.vo;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 对话历史回显：只暴露前端需要的角色、正文与产生时间。
 * 工具调用、system 提示词本来就不落库，这里也不会出现。
 */
@Data
@Builder
public class MessageVO {
    /** user / assistant */
    private String role;
    /** 消息正文 */
    private String text;
    /** 产生时间，序列化为 ISO-8601 本地时间（2026-11-30T17:29:12），前端只取时分显示 */
    private LocalDateTime createdAt;
}
