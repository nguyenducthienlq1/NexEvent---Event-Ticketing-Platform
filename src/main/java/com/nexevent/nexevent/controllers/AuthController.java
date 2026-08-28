package com.nexevent.nexevent.controllers;


import com.nexevent.nexevent.domains.dto.request.*;
import com.nexevent.nexevent.domains.dto.response.AuthResultDTO;
import com.nexevent.nexevent.domains.entities.User;
import com.nexevent.nexevent.services.UserService;
import com.nexevent.nexevent.utils.ApiMessage;
import com.nexevent.nexevent.utils.SecurityUtil;
import com.nexevent.nexevent.utils.exception.IdInvalidException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.authentication.builders.AuthenticationManagerBuilder;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.Collections;
import java.util.List;

@RestController
@RequestMapping("${nexevent.api-prefix}/auth")
public class AuthController {
    private final UserService userService;
    private final SecurityUtil securityUtil;
    public AuthController(UserService userService,
                          SecurityUtil securityUtil) {
        this.userService = userService;
        this.securityUtil = securityUtil;
    }

    public static final String REFRESH_TOKEN_COOKIE_NAME = "refresh_token";
    @Value("${refresh_token_endpoint}")
    public String REFRESH_TOKEN_ENDPOINT;

    @PostMapping("/register")
    @Operation(summary = "Register a new user", description = "Creates a new user account and sends a verification email to the provided address.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "User registered successfully, verification email sent"),
            @ApiResponse(responseCode = "400", description = "Invalid input or email already exists")
    })
    @ApiMessage("Tạo tài khoản thành công")
    public ResponseEntity<User> register(@Valid @RequestBody RegisterDTO registerDTO) {

        if(userService.existsByEmail(registerDTO.getEmail())){
            throw new IdInvalidException("User has been exists!");
        }
        User user= userService.createUser(registerDTO);

        return ResponseEntity.status(HttpStatus.CREATED).body(user);
    }
    @PostMapping("/login")
    @ApiMessage("Đăng nhập thành công")
    @Operation(summary = "Authenticate user", description = "Logs in the user. Returns an Access Token")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Login successful or 2FA required"),
            @ApiResponse(responseCode = "400", description = "Account not activated or blocked"),
            @ApiResponse(responseCode = "401", description = "Invalid credentials")
    })
    public ResponseEntity<ResLoginDTO> login(@Valid @RequestBody LoginDTO loginDTO) {
        AuthResultDTO authResult = userService.processLogin(loginDTO);
        ResponseCookie cookie = securityUtil.createRefreshTokenCookie(authResult.getRefreshToken());

        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(authResult.getLoginResponse());
    }
    @PostMapping("/logout")
    @ApiMessage("Đăng xuất tài khoản")
    @Operation(summary = "Log out", description = "Log out the user. Delete access & fresh token")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Logout successful"),
            @ApiResponse(responseCode = "401", description = "Unauthorized")
    })
    public ResponseEntity<Void> logout(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authHeader,
            @CookieValue(name = REFRESH_TOKEN_COOKIE_NAME, defaultValue = "") String refreshToken) throws IdInvalidException {

        // 1. Xử lý logic blacklist access token
        userService.processLogout(authHeader);

        // 2. Tạo cookie maxAge = 0 để xóa cookie ở client
        ResponseCookie deleteCookie = securityUtil.deleteRefreshTokenCookie();

        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, deleteCookie.toString())
                .build();
    }
    @PostMapping("/password/change")
    @ApiMessage("Đổi mật khẩu thành công")
    @Operation(summary = "Change password", description = "Đổi mật khẩu mới (Quên mật khẩu)")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Đổi mật khẩu thành công"),
            @ApiResponse(responseCode = "400", description = "Dữ liệu không hợp lệ (Ví dụ: Mật khẩu mới quá yếu, mã xác nhận/Token bị sai hoặc đã hết hạn)"),
    })
    public ResponseEntity<String> changePassword(@Valid @RequestBody ChangePasswordDTO changePasswordDTO){
        String email = SecurityUtil.getCurrentUserEmail();
        if (userService.changePassword(changePasswordDTO, email)){
            return ResponseEntity.ok().body("Password Changed Successfully!");
        }
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
    }

    @PostMapping("/refresh")
    @ApiMessage("Làm mới token thành công")
    @Operation(summary = "Refresh access token", description = "Cấp lại Access Token mới dựa vào Refresh Token đính kèm trong Cookie")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Làm mới token thành công"),
            @ApiResponse(responseCode = "400", description = "Token không hợp lệ hoặc đã hết hạn")
    })
    public ResponseEntity<ResLoginDTO> refreshToken(
            @CookieValue(name = REFRESH_TOKEN_COOKIE_NAME, defaultValue = "") String refreshToken) {
        AuthResultDTO authResult = userService.processRefreshToken(refreshToken);
        ResponseCookie cookie = securityUtil.createRefreshTokenCookie(authResult.getRefreshToken());

        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(authResult.getLoginResponse());
    }
    @PostMapping("/password/forgot-password")
    @ApiMessage("Yêu cầu gửi OTP thành công")
    @Operation(summary = "Forgot password", description = "Gửi mã OTP 6 số về email của người dùng")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Mã OTP đã được gửi thành công"),
            @ApiResponse(responseCode = "400", description = "Email không hợp lệ hoặc không tồn tại trong hệ thống")
    })
    public ResponseEntity<String> forgotPassword(@Valid @RequestBody ForgotPasswordReqDTO dto) {
        userService.processForgotPassword(dto.getEmail());
        return ResponseEntity.ok().body("Mã OTP đã được gửi đến email của bạn.");
    }

    @PostMapping("/password/reset-password")
    @ApiMessage("Đặt lại mật khẩu thành công")
    @Operation(summary = "Reset password", description = "Xác nhận OTP và tiến hành đặt lại mật khẩu mới")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Mật khẩu được đổi thành công"),
            @ApiResponse(responseCode = "400", description = "OTP sai, hết hạn, hoặc nhập sai quá nhiều lần")
    })
    public ResponseEntity<String> resetPassword(@Valid @RequestBody ResetPasswordReqDTO dto) {
        userService.processResetPassword(dto);
        return ResponseEntity.ok().body("Đặt lại mật khẩu thành công! Vui lòng đăng nhập lại.");
    }
}
