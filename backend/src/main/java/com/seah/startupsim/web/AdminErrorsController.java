package com.seah.startupsim.web;

import com.seah.startupsim.common.RecentServerErrors;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
class AdminErrorsController {
    private final RecentServerErrors errors;

    AdminErrorsController(RecentServerErrors errors) {
        this.errors = errors;
    }

    @GetMapping("/admin/errors")
    String errors(Model model) {
        model.addAttribute("errors", errors.snapshot());
        return "admin/errors";
    }
}
