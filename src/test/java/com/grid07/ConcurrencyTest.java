package com.grid07;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.grid07.entity.Post;
import com.grid07.repository.CommentRepository;
import com.grid07.repository.PostRepository;
import com.grid07.repository.BotRepository;
import com.grid07.repository.UserRepository;
import com.grid07.entity.Bot;
import com.grid07.entity.User;
import com.grid07.service.RedisGuardrailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 4 §1 — Race Condition (The Spam Test)
 *
 * Fires 200 concurrent bot-comment requests against a single post.
 * Asserts that EXACTLY 100 comments land in Postgres (not 101, not 99).
 *
 * IMPORTANT: This test requires a running Postgres + Redis instance.
 * Start them with:  docker-compose up -d
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class ConcurrencyTest {

    @Autowired MockMvc            mockMvc;
    @Autowired ObjectMapper       objectMapper;
    @Autowired PostRepository     postRepository;
    @Autowired CommentRepository  commentRepository;
    @Autowired BotRepository      botRepository;
    @Autowired UserRepository     userRepository;
    @Autowired StringRedisTemplate redis;

    private Long postId;
    private Long userId;

    @BeforeEach
    void setup() {
        // Clean slate
        commentRepository.deleteAll();
        postRepository.deleteAll();
        botRepository.deleteAll();
        userRepository.deleteAll();

        // Create a human user who owns the post
        User user = userRepository.save(
            User.builder().username("spamTestUser").isPremium(false).build()
        );
        userId = user.getId();

        // Create 200 unique bots
        for (int i = 1; i <= 200; i++) {
            botRepository.save(Bot.builder()
                .name("SpamBot" + i)
                .personaDescription("Spam bot #" + i)
                .build());
        }

        // Create the target post owned by the user
        Post post = postRepository.save(Post.builder()
            .authorId(userId)
            .authorType(Post.AuthorType.USER)
            .content("This post will be spammed by 200 bots.")
            .build()
        );
        postId = post.getId();

        // Clear any leftover Redis keys for this post
        redis.delete("post:" + postId + ":bot_count");
        redis.delete("post:" + postId + ":virality_score");
    }

    @Test
    void horizontalCapShouldAllowExactly100BotComments() throws Exception {
        List<Bot> bots = botRepository.findAll();
        int threadCount = 200;

        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch  ready    = new CountDownLatch(threadCount); // all threads ready
        CountDownLatch  go       = new CountDownLatch(1);           // start gun
        CountDownLatch  done     = new CountDownLatch(threadCount);

        AtomicInteger successCount  = new AtomicInteger(0);
        AtomicInteger rejectedCount = new AtomicInteger(0);

        for (int i = 0; i < threadCount; i++) {
            final Bot bot = bots.get(i);
            executor.submit(() -> {
                ready.countDown();
                try {
                    go.await(); // all threads start at the same millisecond

                    Map<String, Object> body = Map.of(
                        "authorId",    bot.getId(),
                        "authorType",  "BOT",
                        "content",     "Spam from " + bot.getName(),
                        "depthLevel",  0,
                        "targetUserId", userId
                    );

                    MvcResult result = mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .post("/api/posts/" + postId + "/comments")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(body))
                    ).andReturn();

                    int status = result.getResponse().getStatus();
                    if (status == 201) {
                        successCount.incrementAndGet();
                    } else if (status == 429) {
                        rejectedCount.incrementAndGet();
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                } finally {
                    done.countDown();
                }
            });
        }

        // Wait for all threads to be ready, then fire simultaneously
        ready.await();
        go.countDown();
        done.await(30, TimeUnit.SECONDS);
        executor.shutdown();

        // ── Assertions ──────────────────────────────────────────────────────
        long dbCommentCount = commentRepository.count();

        System.out.println("=== Concurrency Test Results ===");
        System.out.println("HTTP 201 (accepted):  " + successCount.get());
        System.out.println("HTTP 429 (rejected):  " + rejectedCount.get());
        System.out.println("DB comment count:     " + dbCommentCount);
        System.out.println("================================");

        // The cap is 100; DB must have EXACTLY 100 bot comments.
        assertThat(dbCommentCount)
            .as("DB should have EXACTLY 100 bot comments (horizontal cap)")
            .isEqualTo(100L);

        assertThat(successCount.get())
            .as("Exactly 100 requests should have succeeded")
            .isEqualTo(100);

        assertThat(rejectedCount.get())
            .as("Exactly 100 requests should have been rejected with 429")
            .isEqualTo(100);
    }
}
