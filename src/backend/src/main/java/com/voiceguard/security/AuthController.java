package com.voiceguard.security;

import com.voiceguard.common.ApiException;
import com.voiceguard.common.GlobalExceptionHandler;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final SeededUserStore userStore;
    private final JwtService jwtService;
    private final LoginRateLimiter loginRateLimiter;

    public AuthController(
            SeededUserStore userStore,
            JwtService jwtService,
            LoginRateLimiter loginRateLimiter
    ) {
        this.userStore = userStore;
        this.jwtService = jwtService;
        this.loginRateLimiter = loginRateLimiter;
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@Valid @RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        String clientIp = resolveClientIp(httpRequest);
        long retryAfter = loginRateLimiter.tryAcquireAttempt(clientIp, request.username());
        if (retryAfter > 0) {
            ProblemDetail problem = GlobalExceptionHandler.buildProblem(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "LOGIN_RATE_LIMITED",
                    "Too many failed login attempts. Please try again later.",
                    null
            );
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .header(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfter))
                    .body(problem);
        }

        AuthenticatedUser user = userStore.authenticate(request.username(), request.password())
                .orElseGet(() -> {
                    loginRateLimiter.recordFailure(clientIp, request.username());
                    throw new ApiException(
                            HttpStatus.UNAUTHORIZED,
                            "INVALID_CREDENTIALS",
                            "Invalid username or password"
                    );
                });

        loginRateLimiter.recordSuccess(clientIp, request.username());
        String token = jwtService.generateToken(user);
        return ResponseEntity.ok(new LoginResponse(
                token,
                "Bearer",
                jwtService.getExpirationSeconds(),
                user.username(),
                user.role()
        ));
    }

    @GetMapping("/me")
    public AuthenticatedUser me(@AuthenticationPrincipal AuthenticatedUser user) {
        return user;
    }

    private String resolveClientIp(HttpServletRequest request) {
        String remoteAddr = request.getRemoteAddr();
        return (remoteAddr != null && !remoteAddr.isBlank()) ? remoteAddr : "unknown";
    }

    public record LoginRequest(
            @NotBlank(message = "username is required") String username,
            @NotBlank(message = "password is required") String password
    ) {
        @Override
        public String toString() {
            return "LoginRequest{username='" + username + "'}";
        }
    }

    public record LoginResponse(
            String accessToken,
            String tokenType,
            long expiresInSeconds,
            String username,
            UserRole role
    ) {
        @Override
        public String toString() {
            return "LoginResponse{username='" + username + "', role=" + role + "}";
        }
    }
}
