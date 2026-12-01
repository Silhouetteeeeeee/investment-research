package com.investmentresearch.app.runtime;

import com.investmentresearch.core.port.SingleInstanceLock;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 用数据目录上的文件锁保住「只有一个进程跑定时任务」。锁随进程退出释放；拿不到锁的副本照常接 HTTP，只跳过调度。
 */
public final class FileSingleInstanceLock implements SingleInstanceLock {
    private static final Logger LOG = LoggerFactory.getLogger(FileSingleInstanceLock.class);

    private final FileChannel channel;
    private final FileLock lock;

    public FileSingleInstanceLock(Path dataDir) {
        Path file = dataDir.resolve("instance.lock");
        FileChannel opened = null;
        FileLock acquired = null;
        try {
            Files.createDirectories(dataDir);
            opened = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            try {
                acquired = opened.tryLock();
            } catch (OverlappingFileLockException heldByThisJvm) {
                // 同一 JVM 里已经有一把锁。本通道没有拿到，关掉它不影响持锁的那一把。
                acquired = null;
            }
            if (acquired == null) {
                LOG.warn("未拿到单实例锁 {}，本进程不跑定时任务", file);
                opened.close();
                opened = null;
            } else {
                LOG.info("已拿到单实例锁 {}，本进程负责定时任务", file);
            }
        } catch (IOException error) {
            LOG.warn("单实例锁不可用，本进程不跑定时任务：{}", file, error);
            if (opened != null) {
                try {
                    opened.close();
                } catch (IOException ignored) {
                    // 打不开锁文件时把通道也收掉
                }
                opened = null;
            }
            acquired = null;
        }
        this.channel = opened;
        this.lock = acquired;
    }

    @Override
    public boolean leader() {
        return lock != null && lock.isValid();
    }

    public void close() throws IOException {
        if (lock != null) {
            lock.release();
        }
        if (channel != null) {
            channel.close();
        }
    }
}
