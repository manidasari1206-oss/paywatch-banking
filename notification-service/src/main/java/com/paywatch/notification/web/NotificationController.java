package com.paywatch.notification.web;

import com.paywatch.notification.domain.NotificationStatus;
import com.paywatch.notification.dto.NotificationResponse;
import com.paywatch.notification.service.NotificationQueryService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.constraints.Pattern;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationController {

    private final NotificationQueryService notifications;

    public NotificationController(NotificationQueryService notifications) {
        this.notifications = notifications;
    }

    @Operation(summary = "Notifications for one account, newest first; optional status filter (SENT or SUPPRESSED)")
    @GetMapping
    public List<NotificationResponse> list(
            @RequestParam @Pattern(regexp = "[A-Za-z0-9-]{1,20}") String account,
            @RequestParam(required = false) NotificationStatus status,
            @RequestParam(defaultValue = "50") int limit) {
        return notifications.forAccount(account, status, limit).stream().map(NotificationResponse::from).toList();
    }
}
