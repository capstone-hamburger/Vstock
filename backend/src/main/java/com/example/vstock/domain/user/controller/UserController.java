package com.example.vstock.domain.user.controller;

import com.example.vstock.domain.user.dto.AccountResponse;
import com.example.vstock.domain.user.dto.CreateUserRequest;
import com.example.vstock.domain.user.dto.EmailAvailabilityResponse;
import com.example.vstock.domain.user.dto.FindEquityHistoryListResponse;
import com.example.vstock.domain.user.dto.UserResponse;
import com.example.vstock.domain.user.service.AccountService;
import com.example.vstock.domain.user.service.AssetSnapshotService;
import com.example.vstock.domain.user.service.UserService;
import com.example.vstock.global.security.CustomUserDetails;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;
    private final AccountService accountService;
    private final AssetSnapshotService assetSnapshotService;

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    public UserResponse createUser(@Valid @RequestBody CreateUserRequest request) {
        return userService.createUser(request);
    }

    @GetMapping("/users/emails/{email}/availability")
    public EmailAvailabilityResponse findEmailAvailability(@PathVariable String email) {
        return userService.findEmailAvailability(email);
    }

    @GetMapping("/users/me")
    public UserResponse findMyInfo(@AuthenticationPrincipal CustomUserDetails userDetails) {
        return userService.findUserById(userDetails.getUserId());
    }

    @GetMapping("/users/me/account")
    public AccountResponse findMyAccount(@AuthenticationPrincipal CustomUserDetails userDetails) {
        return accountService.findAccount(userDetails.getUserId());
    }

    /** 최근 days일의 일별 자산 기록(폐장 시점 기준, 날짜 오름차순). */
    @GetMapping("/users/me/equity-history")
    public FindEquityHistoryListResponse findMyEquityHistory(@AuthenticationPrincipal CustomUserDetails userDetails,
                                                             @RequestParam(required = false) Integer days) {
        return assetSnapshotService.findEquityHistory(userDetails.getUserId(), days);
    }
}
