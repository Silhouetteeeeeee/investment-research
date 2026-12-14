package com.investmentresearch.core.service;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/** 按会话串行执行。引用计数包括尚未进入锁队列的请求，最后一个请求退出时回收。 */
final class ConversationLocks {
    private final ConcurrentHashMap<Long, Entry> entries = new ConcurrentHashMap<>();

    private static final class Entry {
        final ReentrantLock lock = new ReentrantLock(true);
        int users; // 仅在相同 key 的 compute 中访问
    }

    interface Guard extends AutoCloseable {
        @Override
        void close();
    }

    Guard acquire(long id) throws InterruptedException {
        Entry entry = entries.compute(id, (key, existing) -> {
            Entry value = existing == null ? new Entry() : existing;
            value.users++;
            return value;
        });
        // 不在 compute 内等待，否则持有会话锁的线程可能无法完成清理。
        try {
            entry.lock.lockInterruptibly();
        } catch (InterruptedException | RuntimeException | Error failure) {
            release(id);
            throw failure;
        }
        return () -> {
            entry.lock.unlock();
            release(id);
        };
    }

    private void release(long id) {
        entries.compute(id, (key, entry) -> --entry.users == 0 ? null : entry);
    }

    int activeConversations() {
        return entries.size();
    }
}
