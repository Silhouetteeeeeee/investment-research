package com.investmentresearch.app.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.investmentresearch.core.quota.UsageGovernor;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class CallerIdsTest {
    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void uses_the_authentication_name_so_a_future_user_id_slots_in() {
        SecurityContextHolder.getContext()
                .setAuthentication(
                        new UsernamePasswordAuthenticationToken("user-42", null, List.of()));

        assertThat(CallerIds.current()).isEqualTo("user-42");
    }

    @Test
    void missing_authentication_shares_the_anonymous_bucket() {
        assertThat(CallerIds.current()).isEqualTo(UsageGovernor.ANONYMOUS);
    }
}
