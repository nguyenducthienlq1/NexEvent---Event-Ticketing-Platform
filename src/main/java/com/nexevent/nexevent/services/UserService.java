package com.nexevent.nexevent.services;

import com.nexevent.nexevent.configs.rabbitmq.producer.RabbitMQProducer;
import com.nexevent.nexevent.domains.dto.request.ChangePasswordDTO;
import com.nexevent.nexevent.domains.dto.request.OtpEmailMessage;
import com.nexevent.nexevent.domains.dto.request.RegisterDTO;
import com.nexevent.nexevent.domains.dto.request.ResetPasswordReqDTO;
import com.nexevent.nexevent.domains.entities.User;
import com.nexevent.nexevent.domains.enums.Role;
import com.nexevent.nexevent.repositories.UserRepository;

import com.nexevent.nexevent.utils.exception.IdInvalidException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;


import java.security.SecureRandom;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

@Service
public class UserService {

    private static final String REDIS_OTP_PREFIX = "reset_pw:otp:";
    private static final String REDIS_ATTEMPTS_PREFIX = "reset_pw:attempts:";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final RedisTemplate<String, String> redisTemplate;
    private final RabbitMQProducer rabbitMQProducer;

    public  UserService( UserRepository userRepository,
                        PasswordEncoder passwordEncoder,
                         RedisTemplate<String, String> redisTemplate,
                         RabbitMQProducer rabbitMQProducer){
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.redisTemplate = redisTemplate;
        this.rabbitMQProducer = rabbitMQProducer;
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
