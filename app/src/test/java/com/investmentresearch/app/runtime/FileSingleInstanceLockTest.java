package com.investmentresearch.app.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileSingleInstanceLockTest {
    @Test
    void only_one_lock_in_the_same_jvm_is_leader(@TempDir Path dir) throws Exception {
        FileSingleInstanceLock first = new FileSingleInstanceLock(dir);
        FileSingleInstanceLock second = new FileSingleInstanceLock(dir);
        try {
            assertThat(first.leader()).isTrue();
            assertThat(second.leader()).isFalse();
        } finally {
            second.close();
            first.close();
        }

        FileSingleInstanceLock third = new FileSingleInstanceLock(dir);
        try {
            assertThat(third.leader()).isTrue();
        } finally {
            third.close();
        }
    }
}
