package com.grid07.service;

import com.grid07.config.RedisKeys;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationSweeper {

    private final StringRedisTemplate redis;

    @Scheduled(fixedRate = 5 * 60 * 1000, initialDelay = 60_000)
    public void sweepPendingNotifications() {
        log.info("── [CRON Sweeper] Starting pending-notification sweep ──");

        // SCAN for all pending-notif list keys (non-blocking, cursor-based)
        Set<String> keys = redis.keys(RedisKeys.PENDING_NOTIFS_PATTERN);

        if (keys == null || keys.isEmpty()) {
            log.info("── [CRON Sweeper] No pending notifications found. ──");
            return;
        }

        for (String key : keys) {
            processUserNotifications(key);
        }

        log.info("── [CRON Sweeper] Sweep complete. Processed {} user(s). ──", keys.size());
    }

    private void processUserNotifications(String listKey) {
        // Extract userId from key pattern "user:{id}:pending_notifs"
        String userId = extractUserId(listKey);


        List<String> messages = redis.opsForList().range(listKey, 0, -1);

        if (messages == null || messages.isEmpty()) {
            return;
        }

        redis.delete(listKey);

        int totalCount = messages.size();

        String firstMessage = messages.get(0);
        String summary;

        if (totalCount == 1) {
            summary = firstMessage;
        } else {

            String firstBotPart = firstMessage.split(" replied")[0]; // e.g. "Bot BotAlpha"
            summary = "Summarized Push Notification: " + firstBotPart +
                      " and [" + (totalCount - 1) + "] others interacted with your posts.";
        }

        log.info("[CRON Sweeper] User {}: {}", userId, summary);
    }


    private String extractUserId(String key) {
        // key = "user:42:pending_notifs"
        String[] parts = key.split(":");
        return parts.length >= 2 ? parts[1] : "unknown";
    }
}
