package com.seah.startupsim.game;

import jakarta.validation.Valid;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/weekly")
public class WeeklyController {
    private final WeeklyService weekly;
    private final GuestAuth auth;

    WeeklyController(WeeklyService weekly, GuestAuth auth) {
        this.weekly = weekly;
        this.auth = auth;
    }

    @GetMapping
    WeeklyService.Preview preview() {
        return weekly.preview();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    GameResponses.State create(@Valid @RequestBody ChallengeController.Create request,
            @RequestHeader(value = "X-Guest-Token", required = false) String token,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        return weekly.create(auth.resolve(token), key, request.ownerName(), request.shopName());
    }

    @GetMapping("/rankings")
    WeeklyService.Rankings rankings(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate week,
            @RequestParam(required = false) Integer limit) {
        return weekly.rankings(week, limit);
    }
}
