package com.nexevent.nexevent.services;

import com.nexevent.nexevent.configs.rabbitmq.producer.RabbitMQProducer;
import com.nexevent.nexevent.domains.dto.request.*;
import com.nexevent.nexevent.domains.dto.response.AuthResultDTO;
import com.nexevent.nexevent.domains.entities.User;
import com.nexevent.nexevent.domains.enums.Role;
import com.nexevent.nexevent.repositories.UserRepository;

import com.nexevent.nexevent.utils.SecurityUtil;
import com.nexevent.nexevent.utils.exception.IdInvalidException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;

import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.authentication.builders.AuthenticationManagerBuilder;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;


import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

@Service
public class UserService {

    private static final String REDIS_OTP_PREFIX = "reset_pw:otp:";
    private static final String REDIS_ATTEMPTS_PREFIX = "reset_pw:attempts:";
    private static final String REDIS_BLACKLIST_PREFIX = "blacklist:access_token:";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final RedisTemplate<String, String> redisTemplate;
    private final RabbitMQProducer rabbitMQProducer;
    private final AuthenticationManagerBuilder authenticationManagerBuilder;
    private final SecurityUtil securityUtil;

    public  UserService( UserRepository userRepository,
                        PasswordEncoder passwordEncoder,
                         RedisTemplate<String, String> redisTemplate,
                         RabbitMQProducer rabbitMQProducer,
                         AuthenticationManagerBuilder authenticationManagerBuilder,
                         SecurityUtil securityUtil){
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.redisTemplate = redisTemplate;
        this.rabbitMQProducer = rabbitMQProducer;
        this.authenticationManagerBuilder = authenticationManagerBuilder;
        this.securityUtil = securityUtil;
    }

    @Value("${nexevent.order.expired-time-reset-password}")
    private int OTP_EXPIRATION_MINUTES;
    @Value("${nexevent.order.number-of-entry}")
    private int MAX_OTP_ATTEMPTS;

    public Optional<User> getUserByEmail(String email) {
        return userRepository.findByEmail(email);
    }
    public boolean existsByEmail(String email) {
        return userRepository.existsByEmail(email);
    }
    @Transactional
    public User createUser(RegisterDTO loginDTO) {
        User user = User.builder()
                .email(loginDTO.getEmail())
                .fullname(loginDTO.getFullname())
                .phone(loginDTO.getPhone())
                .password(passwordEncoder.encode(loginDTO.getPassword()))
                .isActive(true)
                .role(Role.USER)
                .build();

        this.userRepository.save(user);
        return user;
    }

    public AuthResultDTO processLogin(LoginDTO loginDTO) throws IdInvalidException {
        try {
            User user = userRepository.findByEmail(loginDTO.getEmail())
                    .orElseThrow(() -> new IdInvalidException("Email hoặc mật khẩu không chính xác!"));

            if (!user.isActive()) {
                throw new IdInvalidException("Tài khoản chưa được kích hoạt. Vui lòng nhờ Admin kích hoạt lại");
            }

            UsernamePasswordAuthenticationToken authenticationToken =
                    new UsernamePasswordAuthenticationToken(loginDTO.getEmail(), loginDTO.getPassword());
            Authentication authentication = authenticationManagerBuilder.getObject().authenticate(authenticationToken);

            SecurityContextHolder.getContext().setAuthentication(authentication);

            ResLoginDTO res = new ResLoginDTO();
            res.setUserLogin(new ResLoginDTO.UserLogin(user.getId(), user.getEmail(), user.getFullname()));

            String accessToken = this.securityUtil.createToken(authentication, res);
            res.setAccessToken(accessToken);

            String refreshToken = this.securityUtil.createRefreshToken(user.getEmail(), res);

            return AuthResultDTO.builder()
                    .loginResponse(res)
                    .refreshToken(refreshToken)
                    .build();

        } catch (BadCredentialsException e) {
            throw new IdInvalidException("Email hoặc mật khẩu không chính xác!");
        }
    }

    public AuthResultDTO processRefreshToken(String refreshToken) throws IdInvalidException {
        if (refreshToken == null || refreshToken.trim().isEmpty()) {
            throw new IdInvalidException("Không tìm thấy Refresh Token trong Cookie. Vui lòng đăng nhập lại!");
        }

        try {
            Jwt decodedToken = securityUtil.checkValidRefreshToken(refreshToken);
            String email = decodedToken.getSubject();
            User user = userRepository.findByEmail(email)
                    .orElseThrow(() -> new IdInvalidException("Tài khoản không tồn tại!"));

            if (!user.isActive()) {
                throw new IdInvalidException("Tài khoản đã bị khóa!");
            }

            List<SimpleGrantedAuthority> authorities = Collections.singletonList(
                    new SimpleGrantedAuthority(user.getRole().name())
            );
            Authentication authentication = new UsernamePasswordAuthenticationToken(email, null, authorities);

            ResLoginDTO res = new ResLoginDTO();
            res.setUserLogin(new ResLoginDTO.UserLogin(user.getId(), user.getEmail(), user.getFullname()));

            String newAccessToken = this.securityUtil.createToken(authentication, res);
            res.setAccessToken(newAccessToken);

            String newRefreshToken = this.securityUtil.createRefreshToken(user.getEmail(), res);

            return AuthResultDTO.builder()
                    .loginResponse(res)
                    .refreshToken(newRefreshToken)
                    .build();

        } catch (IdInvalidException e) {
            throw e;
        } catch (Exception e) {
            throw new IdInvalidException("Refresh Token không hợp lệ hoặc đã hết hạn. Vui lòng đăng nhập lại!");
        }
    }

    public void processLogout(String authHeader){
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            throw new IdInvalidException("Access Token không hợp lệ hoặc thiếu Authorization Header!");
        }
        String accessToken = authHeader.substring(7);

        try {
            // 2. Decode token để lấy thời gian hết hạn (ExpiresAt)
            // Lưu ý: dùng hàm checkValidToken/decode từ securityUtil hiện có của bạn
            Jwt jwt = securityUtil.checkValidRefreshToken(accessToken);
            Instant expiresAt = jwt.getExpiresAt();

            if (expiresAt != null) {
                long remainingSeconds = Duration.between(Instant.now(), expiresAt).getSeconds();

                if (remainingSeconds > 0) {
                    String blacklistKey = REDIS_BLACKLIST_PREFIX + accessToken;
                    redisTemplate.opsForValue().set(blacklistKey, "revoked", remainingSeconds, TimeUnit.SECONDS);
                }
            }

            SecurityContextHolder.clearContext();

        } catch (Exception e) {
            throw new IdInvalidException("Token không hợp lệ hoặc đã hết hạn!");
        }
    }

    public boolean changePassword(ChangePasswordDTO changePasswordDTO, String email) {
        User user = userRepository.findByEmail(email).orElse(null);
        if (user == null) {
            return false;
        }

        if (!passwordEncoder.matches(changePasswordDTO.getOldPassword(), user.getPassword())) {
            return false;
        }

        if (!changePasswordDTO.getNewPassword().equals(changePasswordDTO.getConfirmPassword())) {
            return false;
        }

        user.setPassword(passwordEncoder.encode(changePasswordDTO.getNewPassword()));
        userRepository.save(user);
        return true;
    }


    public void processForgotPassword(String email) {
        userRepository.findByEmail(email)
                .orElseThrow(() -> new IdInvalidException("Couldn't find User with this Email!"));
        String otp = String.valueOf(100000 + new SecureRandom().nextInt(900000));

        String otpKey = getOtpKey(email);
        String attemptKey = getAttemptKey(email);

        redisTemplate.opsForValue().set(otpKey, otp, OTP_EXPIRATION_MINUTES, TimeUnit.MINUTES);
        redisTemplate.opsForValue().set(attemptKey, "0", OTP_EXPIRATION_MINUTES, TimeUnit.MINUTES);

        rabbitMQProducer.sendOtpEmailMessage(
                OtpEmailMessage.builder()
                        .email(email)
                        .otp(otp)
                        .build()
        );
    }

    @Transactional
    public void processResetPassword(ResetPasswordReqDTO dto)  {
        // 1. Check xác nhận mật khẩu
        if (!dto.getNewPassword().equals(dto.getConfirmPassword())) {
            throw new IdInvalidException("Confirm Password no match Password!");
        }

        String email = dto.getEmail();
        String otpKey = getOtpKey(email);
        String attemptKey = getAttemptKey(email);

        // 2. Lấy OTP từ Redis
        String savedOtp = redisTemplate.opsForValue().get(otpKey);
        if (savedOtp == null) {
            throw new IdInvalidException("The OTP code has expired or not exists. Send another request, Please!");
        }

        // 3. Check số lần nhập sai
        String attemptsStr = redisTemplate.opsForValue().get(attemptKey);
        int attempts = (attemptsStr != null) ? Integer.parseInt(attemptsStr) : 0;
        if (attempts >= MAX_OTP_ATTEMPTS) {
            redisTemplate.delete(otpKey);
            throw new IdInvalidException("The OTP is entered incorrectly more than " + MAX_OTP_ATTEMPTS + " times. OTP have canceled!");
        }

        // 4. Đối chiếu OTP
        if (!savedOtp.equals(dto.getOtp())) {
            redisTemplate.opsForValue().increment(attemptKey);
            throw new IdInvalidException("The OTP incorrectly received the saved OTP!");
        }

        // 5. Cập nhật mật khẩu mới xuống Database
        User user = userRepository.findByEmail(email).get();
        user.setPassword(passwordEncoder.encode(dto.getNewPassword()));
        userRepository.save(user);

        // 6. Xóa OTP khỏi Redis

        clearRedisOtp(email);
    }

    private String getOtpKey(String email) {
        return REDIS_OTP_PREFIX + email;
    }

    private String getAttemptKey(String email) {
        return REDIS_ATTEMPTS_PREFIX + email;
    }

    private void clearRedisOtp(String email) {
        redisTemplate.delete(getOtpKey(email));
        redisTemplate.delete(getAttemptKey(email));
    }

}
