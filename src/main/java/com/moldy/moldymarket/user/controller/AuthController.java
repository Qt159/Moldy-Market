package com.moldy.moldymarket.user.controller;

import org.springframework.beans.factory.annotation.Value;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.response.ApiResponse;
import com.moldy.moldymarket.security.jwt.JwtProperties;
import com.moldy.moldymarket.user.dto.request.*;
import com.moldy.moldymarket.user.dto.response.AccessTokenResponse;
import com.moldy.moldymarket.user.dto.response.AuthResponse;
import com.moldy.moldymarket.user.dto.response.RegisterResponse;
import com.moldy.moldymarket.user.service.AuthenticationService;
import com.moldy.moldymarket.user.service.EmailVerificationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthenticationService authenticationService;
    private static final String REFRESH_COOKIE_NAME = "moldy_refresh";
    private static final String ADMIN_REFRESH_COOKIE_NAME = "moldy_admin_refresh";
    private static final String AUTH_REQUEST_HEADER = "X-Moldy-Auth";
    @Value("${security.cookie.same-site:None}")
    private String refreshCookieSameSite = "None";
    private final JwtProperties jwtProperties;
    private final EmailVerificationService emailVerificationService;

    @PostMapping("/register")
    public ResponseEntity<ApiResponse<RegisterResponse>> register(
            @Valid @RequestBody RegisterRequest request,
            HttpServletRequest httpServletRequest
            ) {
        RegisterResponse registerRespone = authenticationService.register(request, httpServletRequest.getRemoteAddr());
        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(
                        ApiResponse.success(
                                "Registration successfull",
                                registerRespone
                        )
                );
    }

    @PostMapping(value = "/login")
    public ResponseEntity<ApiResponse<AccessTokenResponse>> login(
            @Valid @RequestBody LoginRequest request,
            HttpServletRequest httpServletRequest,
            @RequestHeader(name = AUTH_REQUEST_HEADER, required = false) String authHeader
            ) {
        String cookieName = refreshCookieName(authHeader);

        AuthResponse response = authenticationService.login(request, httpServletRequest.getRemoteAddr());

        return tokenResponse("Login successful", response, cookieName);
    }

    @PostMapping(value = "/refresh")
    public ResponseEntity<ApiResponse<AccessTokenResponse>> refresh(
            @CookieValue(name = REFRESH_COOKIE_NAME, required = false) String userToken,
            @CookieValue(name = ADMIN_REFRESH_COOKIE_NAME, required = false) String adminToken,
            @RequestHeader(name = AUTH_REQUEST_HEADER, required = false) String authHeader
    ) {
        String cookieName = refreshCookieName(authHeader);
        String refreshToken = ADMIN_REFRESH_COOKIE_NAME.equals(cookieName) ? adminToken : userToken;

        if (refreshToken == null || refreshToken.isBlank()) {
            throw new AppException(ErrorCode.REFRESH_TOKEN_INVALID);
        }

        AuthResponse response = authenticationService.refresh(refreshToken);
        return tokenResponse("Token refreshed successfully", response, cookieName);
    }

    @PostMapping(value = "/logout")
    public ResponseEntity<ApiResponse<Void>> logout(
            @CookieValue(name = REFRESH_COOKIE_NAME, required = false) String userToken,
            @CookieValue(name = ADMIN_REFRESH_COOKIE_NAME, required = false) String adminToken,
            @RequestHeader(name = AUTH_REQUEST_HEADER, required = false) String authHeader
    ) {
        String cookieName = refreshCookieName(authHeader);
        String refreshToken = ADMIN_REFRESH_COOKIE_NAME.equals(cookieName) ? adminToken : userToken;

        if (refreshToken != null && !refreshToken.isBlank()) {
            authenticationService.logout(refreshToken);
        }

        ResponseCookie expiredCookie = refreshCookie(cookieName, "", Duration.ZERO);

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, expiredCookie.toString())
                .body(ApiResponse.success("Logged out successfully", null));
    }

    @PostMapping("/verify-email")
    public ResponseEntity<ApiResponse<Void>> verifyEmail(
            @Valid @RequestBody VerifyEmailRequest request,
            HttpServletRequest servletRequest
            ) {
        emailVerificationService.verify(
                request.email(),
                request.code(),
                request.password(),
                servletRequest.getRemoteAddr()
        );

        return ResponseEntity.ok(ApiResponse.<Void>success(null));
    }

    @PostMapping("/resend-verification")
    public ResponseEntity<ApiResponse<Void>> resendVerification(
            @Valid @RequestBody ResendVerificationRequest request,
            HttpServletRequest servletRequest
            ) {
        emailVerificationService.resend(
                request.email(),
                servletRequest.getRemoteAddr()
        );

        return ResponseEntity.ok(ApiResponse.<Void>success(null));
    }

    private ResponseCookie refreshCookie(String name, String token, Duration maxAge) {
        return ResponseCookie.from(name, token)
                .httpOnly(true)
                .secure(true)
                .sameSite(refreshCookieSameSite)
                .path("/api/v1/auth")
                .maxAge(maxAge)
                .build();
    }

    private ResponseEntity<ApiResponse<AccessTokenResponse>> tokenResponse(
            String message,
            AuthResponse response,
            String cookieName
    ) {
        AccessTokenResponse body = new AccessTokenResponse(
                response.userId(),
                response.email(),
                response.fullName(),
                response.accessToken(),
                response.tokenType()
        );

        ResponseCookie cookie = refreshCookie(
                cookieName,
                response.refreshToken(),
                Duration.ofMillis(jwtProperties.refreshTokenExpiration())
        );

        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(ApiResponse.success(message, body));
    }

    private String refreshCookieName(String authHeader) {
        if ("1".equals(authHeader)) return REFRESH_COOKIE_NAME;
        if ("admin".equals(authHeader)) return ADMIN_REFRESH_COOKIE_NAME;
        throw new AppException(ErrorCode.INVALID_REQUEST, "Invalid X-Moldy-Auth header");
    }
}
