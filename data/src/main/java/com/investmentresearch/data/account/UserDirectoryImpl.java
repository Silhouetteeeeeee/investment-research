package com.investmentresearch.data.account;

import com.investmentresearch.core.auth.ActingUser;
import com.investmentresearch.core.port.UserDirectory;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class UserDirectoryImpl implements UserDirectory {
    private final UserAccountStore accounts;

    public UserDirectoryImpl(UserAccountStore accounts) {
        this.accounts = accounts;
    }

    @Override
    public List<ActingUser.Principal> list() {
        return accounts.list().stream()
                .filter(row -> !"PENDING".equals(row.passwordHash()))
                .map(row -> new ActingUser.Principal(row.id(), row.username(), row.role()))
                .toList();
    }
}
