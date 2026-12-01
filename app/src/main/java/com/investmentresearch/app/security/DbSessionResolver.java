package com.investmentresearch.app.security;

import com.investmentresearch.core.auth.ActingUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class DbSessionResolver implements SessionResolver {
    private final AuthService auth;

    public DbSessionResolver(AuthService auth) {
        this.auth = auth;
    }

    @Override
    public Optional<ActingUser.Principal> resolve(
            HttpServletRequest request, HttpServletResponse response) {
        String token = SessionCookies.read(request);
        Optional<AuthService.Resolved> resolved = auth.resolve(token);
        if (resolved.isEmpty()) {
            return Optional.empty();
        }
        long remainingMillis = resolved.get().absoluteExpiresAt() - System.currentTimeMillis();
        if (token != null && remainingMillis > 1000L) {
            SessionCookies.write(request, response, token, (int) (remainingMillis / 1000L));
        }
        return resolved.map(AuthService.Resolved::principal);
    }
}
