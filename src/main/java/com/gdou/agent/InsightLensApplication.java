package com.gdou.agent;

import lombok.extern.slf4j.Slf4j;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.transaction.annotation.EnableTransactionManagement;

@Slf4j
@SpringBootApplication
@MapperScan("com.gdou.agent.mapper")
@EnableTransactionManagement
public class InsightLensApplication {

    public static void main(String[] args) {
        try {
            SpringApplication.run(InsightLensApplication.class, args);
        } catch (Throwable e) {
            // 启动失败必须立刻退出：MCP 子进程等非守护线程会把 JVM 挂住，
            // 桌面端只能等到 120 秒空闲超时才报「卡住」，真正的原因反而被埋掉
            log.error("[boot] 启动失败，进程退出：{}", e.getMessage(), e);
            System.exit(1);
        }
    }

}
