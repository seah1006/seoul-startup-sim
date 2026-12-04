package com.seah.startupsim.game;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/challenges")
public class ChallengeController {
    public record Create(@Size(max = 40) String ownerName, @Size(max = 80) String shopName) {}

    private final ChallengeService challenges;
    private final GuestAuth auth;

    public ChallengeController(ChallengeService challenges, GuestAuth auth) {
        this.challenges = challenges;
        this.auth = auth;
    }

    @GetMapping("/{source}")
    public ChallengeRecord.Preview preview(@PathVariable long source) {
        return challenges.preview(source);
    }

    @PostMapping("/{source}")
    @ResponseStatus(HttpStatus.CREATED)
    public GameResponses.State create(@PathVariable long source, @Valid @RequestBody Create request,
            @RequestHeader(value = "X-Guest-Token", required = false) String token,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return challenges.create(source, auth.resolve(token), key, request.ownerName(), request.shopName());
    }
}
