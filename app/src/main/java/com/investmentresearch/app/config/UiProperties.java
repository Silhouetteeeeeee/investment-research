package com.investmentresearch.app.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 部署级开关。账户体系还没接上之前，分不出「这个人是管理员」，只能整站打开或关掉监控页。
 * 默认关闭，避免把主机 CPU 和内存暴露给打开页面的人。
 */
@ConfigurationProperties(prefix = "app.ui")
public record UiProperties(boolean admin) {}
