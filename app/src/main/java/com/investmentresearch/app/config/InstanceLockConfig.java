package com.investmentresearch.app.config;

import com.investmentresearch.app.runtime.FileSingleInstanceLock;
import java.nio.file.Path;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** 定时任务的进程锁，跟交易配置解耦：股票主表的每日刷新也要看它。 */
@Configuration
public class InstanceLockConfig {
    @Bean(destroyMethod = "close")
    public FileSingleInstanceLock singleInstanceLock(Environment environment) {
        // 与 datasource 的 ${APP_DATA_DIR:./var} 同一处，副本共享这个目录才会互斥
        return new FileSingleInstanceLock(Path.of(environment.getProperty("APP_DATA_DIR", "./var")));
    }
}
