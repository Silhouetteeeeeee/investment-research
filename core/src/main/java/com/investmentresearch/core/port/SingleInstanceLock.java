package com.investmentresearch.core.port;

/**
 * 定时任务的单实例门闩。多副本共享同一数据目录时，只有 {@link #leader()} 为真的进程跑交易调度和股票主表的定时刷新。
 */
public interface SingleInstanceLock {
    boolean leader();

    /** 单进程测试，以及还没装配文件锁时：当前进程就是主实例。 */
    SingleInstanceLock LEADER = () -> true;
}
