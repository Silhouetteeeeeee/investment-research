package com.investmentresearch.app.security;

import java.util.UUID;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class BCryptPasswordHasher implements PasswordHasher {
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);
    private final String dummyHash = encoder.encode(UUID.randomUUID().toString());

    @Override
    public String hash(String password) {
        return encoder.encode(password);
    }

    @Override
    public boolean matches(String password, String hash) {
        if (password == null || hash == null || hash.isBlank() || "PENDING".equals(hash)) {
            dummyMatch(password == null ? "" : password);
            return false;
        }
        return encoder.matches(password, hash);
    }

    @Override
    public void dummyMatch(String password) {
        encoder.matches(password == null ? "" : password, dummyHash);
    }
}
