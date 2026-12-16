package com.inshot.hx.myhelper.controller;

import com.inshot.hx.myhelper.common.api.ApiResponse;
import com.inshot.hx.myhelper.dto.request.LoginRequest;
import com.inshot.hx.myhelper.dto.request.RegisterRequest;
import com.inshot.hx.myhelper.dto.response.LoginResponse;
import com.inshot.hx.myhelper.dto.response.RegisterResponse;
import com.inshot.hx.myhelper.entity.User;
import com.inshot.hx.myhelper.service.UserService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/users")
public class UserController {

    private final UserService userService;

    public UserController(UserService userService) {
        this.userService = userService;
    }

    @PostMapping(value = "/register", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<RegisterResponse> register(@RequestBody RegisterRequest request) {
        return ApiResponse.success(userService.register(request));
    }

    @PostMapping(value = "/login")
    public ApiResponse<LoginResponse> login(@RequestBody LoginRequest loginRequest){
        return ApiResponse.success(userService.login(loginRequest));
    }

    @GetMapping("/all")
    public ApiResponse<List<User>> getAllUser(){
        return ApiResponse.success(userService.getAllUser());
    }
}
