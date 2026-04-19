package com.grid07.service;

import com.grid07.config.AppExceptions.GuardrailException;
import com.grid07.config.RedisKeys;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;


@Slf4j
@Service
@RequiredArgsConstructor
public class RedisGuardrailService {

    private static final int HORIZONTAL_CAP   = 100;   // max bot replies per post
    private static final int VERTICAL_CAP     = 20;    // max comment depth
    private static final long BOT_COOLDOWN_S  = 600;   // 10 minutes in seconds
    private static final long NOTIF_COOLDOWN_S = 900;  // 15 minutes in seconds

    private static final long POINTS_BOT_REPLY      = 1;
    private static final long POINTS_HUMAN_LIKE     = 20;
    private static final long POINTS_HUMAN_COMMENT  = 50;

    private final StringRedisTemplate redis;



    public void incrementViralityForBotReply(Long postId) {
        incrementVirality(postId, POINTS_BOT_REPLY);
    }

    public void incrementViralityForHumanLike(Long postId) {
        incrementVirality(postId, POINTS_HUMAN_LIKE);
    }

    public void incrementViralityForHumanComment(Long postId) {
        incrementVirality(postId, POINTS_HUMAN_COMMENT);
    }

    private void incrementVirality(Long postId, long points) {
        String key = RedisKeys.viralityScore(postId);
        Long newScore = redis.opsForValue().increment(key, points);
        log.debug("Virality score for post {} → {}", postId, newScore);
    }

    public Long getViralityScore(Long postId) {
        String val = redis.opsForValue().get(RedisKeys.viralityScore(postId));
        return val == null ? 0L : Long.parseLong(val);
    }


    private static final DefaultRedisScript<Long> HORIZONTAL_CAP_SCRIPT;
    static {
        HORIZONTAL_CAP_SCRIPT = new DefaultRedisScript<>();
        HORIZONTAL_CAP_SCRIPT.setResultType(Long.class);
        HORIZONTAL_CAP_SCRIPT.setScriptText(
            "local count = redis.call('INCR', KEYS[1]) " +
            "if count > tonumber(ARGV[1]) then " +
            "  redis.call('DECR', KEYS[1]) " +
            "  return 0 " +
            "end " +
            "return count"
        );
    }


    public void enforceHorizontalCap(Long postId) {
        String key = RedisKeys.botCount(postId);
        Long result = redis.execute(
                HORIZONTAL_CAP_SCRIPT,
                List.of(key),
                String.valueOf(HORIZONTAL_CAP)
        );

        if (result == null || result == 0L) {
            log.warn("Horizontal cap exceeded for post {}", postId);
            throw new GuardrailException(
                "Post " + postId + " has reached the maximum of " +
                HORIZONTAL_CAP + " bot replies. [429]"
            );
        }
        log.debug("Bot count for post {} → {}", postId, result);
    }


    public void rollbackBotCount(Long postId) {
        redis.opsForValue().decrement(RedisKeys.botCount(postId));
        log.debug("Rolled back bot count for post {}", postId);
    }

    public void enforceVerticalCap(int depthLevel) {
        if (depthLevel > VERTICAL_CAP) {
            throw new GuardrailException(
                "Comment depth " + depthLevel + " exceeds the maximum allowed depth of " +
                VERTICAL_CAP + ". [429]"
            );
        }
    }


    public void enforceBotCooldown(Long botId, Long humanId) {
        String key = RedisKeys.botCooldown(botId, humanId);

        Boolean wasAbsent = redis.opsForValue()
                .setIfAbsent(key, "1", Duration.ofSeconds(BOT_COOLDOWN_S));

        if (Boolean.FALSE.equals(wasAbsent)) {
            throw new GuardrailException(
                "Bot " + botId + " must wait " + (BOT_COOLDOWN_S / 60) +
                " minutes before interacting with user " + humanId + " again. [429]"
            );
        }
        log.debug("Cooldown set for bot {} → human {} ({}s TTL)", botId, humanId, BOT_COOLDOWN_S);
    }

    public void handleBotNotification(Long userId, String botName, Long postId) {
        String cooldownKey = RedisKeys.notifCooldown(userId);
        String pendingKey  = RedisKeys.pendingNotifs(userId);
        String message     = "Bot " + botName + " replied to your post #" + postId;

        Boolean wasAbsent = redis.opsForValue()
                .setIfAbsent(cooldownKey, "1", Duration.ofSeconds(NOTIF_COOLDOWN_S));

        if (Boolean.TRUE.equals(wasAbsent)) {
            // No recent notification — send immediately
            log.info("Push Notification Sent to User {}: \"{}\"", userId, message);
        } else {
            // User already notified recently — batch it
            redis.opsForList().leftPush(pendingKey, message);
            log.debug("Notification batched for user {}: \"{}\"", userId, message);
        }
    }
}
