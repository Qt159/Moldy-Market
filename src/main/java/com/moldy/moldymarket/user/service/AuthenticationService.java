package com.moldy.moldymarket.user.service;

import java.util.Locale;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import com.moldy.moldymarket.common.ratelimit.RateLimitPolicy;
import com.moldy.moldymarket.common.ratelimit.InMemoryRateLimiter;
import com.moldy.moldymarket.common.ratelimit.RateLimiter;
import com.moldy.moldymarket.role.entity.Role;
import com.moldy.moldymarket.role.repository.RoleRepository;
import com.moldy.moldymarket.security.jwt.JwtService;
import com.moldy.moldymarket.security.refreshToken.service.RefreshTokenService;
import com.moldy.moldymarket.security.user.CustomUserDetails;
import com.moldy.moldymarket.user.dto.response.AuthResponse;
import com.moldy.moldymarket.user.dto.request.LoginRequest;
import com.moldy.moldymarket.user.dto.request.RegisterRequest;
import com.moldy.moldymarket.user.dto.response.RegisterResponse;
import com.moldy.moldymarket.user.entity.User;
import com.moldy.moldymarket.user.entity.UserStatus;
import com.moldy.moldymarket.user.mapper.UserMapper;
import com.moldy.moldymarket.user.repository.UserRepository;
import com.moldy.moldymarket.userrole.entity.UserRole;
import com.moldy.moldymarket.userrole.repository.UserRoleRepository;
import com.moldy.moldymarket.wallet.entity.Wallet;
import com.moldy.moldymarket.wallet.service.WalletService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@Transactional(readOnly = true)
@AllArgsConstructor
public class AuthenticationService {
    private final AuthenticationManager authenticationManager;
    private final UserRepository userRepository;
    private final JwtService jwtService;
    private final PasswordEncoder passwordEncoder;
    private final UserMapper userMapper;
    private final RefreshTokenService refreshTokenService;
    private final RoleRepository roleRepository;
    private final UserRoleRepository userRoleRepository;
    private final RateLimiter rateLimiter;
    private final WalletService walletService;
    private final EmailVerificationService emailVerificationService;

    @Transactional
    public AuthResponse login(LoginRequest request, String clientIp) {
        rateLimiter.check(RateLimitPolicy.LOGIN_PER_IP, clientIp);
        String normalizedEmail = request.email().trim().toLowerCase(Locale.ROOT);
        rateLimiter.check(RateLimitPolicy.LOGIN_PER_ACCOUNT, normalizedEmail);

        Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(
                            normalizedEmail,
                            request.password()
                    )
            );
        } catch (DisabledException e) {
            throw new AppException(ErrorCode.ACCOUNT_DISABLED);
        } catch (LockedException e) {
            throw new AppException(ErrorCode.ACCOUNT_LOCKED);
        } catch (AuthenticationException e) {
            throw new AppException(ErrorCode.INVALID_CREDENTIALS);
        }

        CustomUserDetails userDetails = (CustomUserDetails) authentication.getPrincipal();
        User user = userDetails.getUser();

        // The password may have changed after authentication and before taking the user lock.
        if (userRepository.findPasswordHashForUpdate(user.getId())
                .filter(hash -> hash.equals(user.getPasswordHash())).isEmpty()) {
            throw new AppException(ErrorCode.INVALID_CREDENTIALS);
        }

        String accessToken = jwtService.generateAccessToken(user);
        String refreshToken = refreshTokenService.issueToken(user);

        return new AuthResponse(
                user.getId(),
                user.getEmail(),
                user.getFullName(),
                accessToken,
                refreshToken,
                "Bearer"
        );
    }

    @Transactional(noRollbackFor = RefreshTokenService.SessionRevokedException.class)
    public AuthResponse refresh(String rawRefreshToken) {
        RefreshTokenService.RotationResult result = refreshTokenService.rotate(rawRefreshToken);
        User user = result.user();

        String newAccessToken = jwtService.generateAccessToken(user);

        return new AuthResponse(
                user.getId(),
                user.getEmail(),
                user.getFullName(),
                newAccessToken,
                result.newRawToken(),
                "Bearer"
        );
    }

    @Transactional
    public void logout(String rawRefreshToken) {
        refreshTokenService.revoke(rawRefreshToken);
    }

    @Transactional
    public RegisterResponse register(RegisterRequest request, String clientIp) {
        rateLimiter.check(RateLimitPolicy.REGISTER_PER_IP, clientIp);

        String normalizedEmail = request.email().trim().toLowerCase(Locale.ROOT);

        User existingUser = userRepository.findByEmailIgnoreCase(normalizedEmail)
                .orElse(null);

        if (existingUser != null) {
            if (existingUser.getStatus() == UserStatus.PENDING_VERIFICATION) {
                throw new AppException(ErrorCode.EMAIL_NOT_VERIFIED);
            }

            throw new AppException(ErrorCode.EMAIL_ALREADY_EXISTS);
        }

        String phone = request.phone() == null ? "" : request.phone().strip();
        if (!phone.isEmpty() && userRepository.existsByPhone(phone)) {
            throw new AppException(ErrorCode.PHONE_ALREADY_EXISTS);
        }

        User user = userMapper.toEntity(request);

        user.setEmail(normalizedEmail);
        user.setPhone(phone.isEmpty() ? null : phone);
        user.setFullName(request.fullName().trim());
        user.setPasswordHash(
                passwordEncoder.encode(request.password())
        );
        user.setStatus(UserStatus.PENDING_VERIFICATION);

        User savedUser = userRepository.save(user);

        Role userRole = roleRepository.findByName("USER")
                .orElseThrow(() -> new AppException(ErrorCode.ROLE_NOT_FOUND));
        userRoleRepository.save(new UserRole(savedUser, userRole, null));

        //create wallet
        walletService.createWalletForUser(savedUser.getId());

        emailVerificationService.sendInitialCode(savedUser);

        return userMapper.toRegisterResponse(savedUser);
    }

}
