package com.investmentresearch.core.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class ConversationLocksTest {
    private final ConversationLocks locks = new ConversationLocks();

    @Test
    void releases_idle_conversations_even_when_work_fails() throws Exception {
        for (long id = 0; id < 10000; id++) {
            try (var guard = locks.acquire(id)) {
                assertThat(locks.activeConversations()).isOne();
            }
        }
        assertThatThrownBy(() -> {
            try (var guard = locks.acquire(42)) {
                throw new IllegalStateException("failed turn");
            }
        }).isInstanceOf(IllegalStateException.class);
        assertThat(locks.activeConversations()).isZero();
    }

    @Test
    void interrupt_drops_waiter_but_keeps_owner_and_other_conversations_independent() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor();
                var owner = locks.acquire(7)) {
            Future<?> waiting = pool.submit(() -> {
                started.countDown();
                try (var ignored = locks.acquire(7)) {
                    throw new AssertionError("overlap");
                } catch (InterruptedException expected) {
                    stopped.countDown();
                }
            });
            assertThat(started.await(3, TimeUnit.SECONDS)).isTrue();
            waiting.cancel(true);
            assertThat(stopped.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(pool.submit(() -> {
                try (var other = locks.acquire(8)) {
                    return locks.activeConversations();
                }
            }).get(3, TimeUnit.SECONDS)).isEqualTo(2);
            assertThat(locks.activeConversations()).isOne();
        }
        assertThat(locks.activeConversations()).isZero();
    }

    @Test
    void handoff_never_splits_a_busy_key_across_two_locks() throws Exception {
        AtomicInteger inside = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Future<?>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                tasks.add(pool.submit(() -> {
                    for (int turn = 0; turn < 500; turn++) {
                        try (var guard = locks.acquire(11)) {
                            assertThat(inside.incrementAndGet()).isOne();
                            Thread.yield();
                            inside.decrementAndGet();
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> task : tasks) task.get();
        }
        assertThat(locks.activeConversations()).isZero();
    }
}
