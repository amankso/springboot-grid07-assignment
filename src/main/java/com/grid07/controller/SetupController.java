package com.grid07.controller;

import com.grid07.dto.ApiResponse;
import com.grid07.entity.Bot;
import com.grid07.entity.User;
import com.grid07.service.SeedService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;


@RestController
@RequestMapping("/api/setup")
@RequiredArgsConstructor
public class SetupController {

    private final SeedService seedService;

    @PostMapping("/users")
    public ResponseEntity<ApiResponse<User>> createUser(@RequestBody CreateUserRequest req) {
        User user = seedService.createUser(req.getUsername(), Boolean.TRUE.equals(req.getIsPremium()));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok("User created", user));
    }

    @PostMapping("/bots")
    public ResponseEntity<ApiResponse<Bot>> createBot(@RequestBody CreateBotRequest req) {
        Bot bot = seedService.createBot(req.getName(), req.getPersonaDescription());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok("Bot created", bot));
    }



    @Data
    public static class CreateUserRequest {
        private String  username;
        private Boolean isPremium;
    }

    @Data
    public static class CreateBotRequest {
        private String name;
        private String personaDescription;
    }
}
