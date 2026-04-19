# Grid07 Spring Boot Assignment

A robust, high-performance Spring Boot microservice that acts as a central API gateway and guardrail system using Redis for distributed state and PostgreSQL as the source of truth.

---

## Tech Stack

| Layer | Technology |
|---|---|
| Language | Java 17 |
| Framework | Spring Boot 3.2.5 |
| Database | PostgreSQL 15 |
| Cache / State | Redis 7 |
| Build Tool | Maven |
| Containerisation | Docker + Docker Compose |

---

## Project Structure

```
src/main/java/com/grid07/
├── Grid07Application.java          ← Entry point (@EnableScheduling)
├── config/
│   ├── RedisConfig.java            ← StringRedisTemplate + RedisTemplate beans
│   ├── RedisKeys.java              ← Centralised Redis key registry
│   ├── AppExceptions.java          ← Custom exceptions (404, 409, 429)
│   └── GlobalExceptionHandler.java ← @RestControllerAdvice
├── controller/
│   ├── PostController.java         ← Phase 1 REST endpoints
│   └── SetupController.java        ← Seed users/bots for testing
├── dto/
│   ├── ApiResponse.java
│   ├── CreatePostRequest.java
│   ├── CreateCommentRequest.java
│   └── LikeRequest.java
├── entity/
│   ├── User.java
│   ├── Bot.java
│   ├── Post.java
│   ├── Comment.java
│   └── Like.java
├── repository/
│   ├── UserRepository.java
│   ├── BotRepository.java
│   ├── PostRepository.java
│   ├── CommentRepository.java
│   └── LikeRepository.java
└── service/
    ├── PostService.java            ← Core business logic + guardrail orchestration
    ├── RedisGuardrailService.java  ← Phase 2: Virality + Atomic Locks
    ├── NotificationSweeper.java    ← Phase 3: CRON sweeper
    └── SeedService.java
```

---

## How to Run

### Step 1 — Start Postgres and Redis

```bash
docker-compose up -d
```

Verify both containers are healthy:

```bash
docker-compose ps
```

### Step 2 — Build and Run the Application

```bash
mvn clean package -DskipTests
mvn spring-boot:run
```

The server starts at `http://localhost:8080`.

### Step 3 — Test with Postman

Import `Grid07_Postman_Collection.json` into Postman.

Run requests in this order:

1. **Setup → Create User** — note the returned `id` (set as `userId` variable)
2. **Setup → Create Bot** — note the returned `id` (set as `botId` variable)
3. **Phase 1 → Create Post** — note returned `id` (set as `postId` variable)
4. **Phase 2 → Bot Comment (Valid)** — should return HTTP 201
5. **Phase 2 → Bot Comment - Cooldown Check** — should return HTTP 429 within 10 min
6. **Phase 2 → Vertical Cap Exceeded** — depth 21 → HTTP 429
7. **Phase 2 → Virality** — check the score

---

## API Reference

| Method | Endpoint | Description |
|---|---|---|
| POST | `/api/setup/users` | Create a user |
| POST | `/api/setup/bots` | Create a bot |
| POST | `/api/posts` | Create a post |
| POST | `/api/posts/{postId}/comments` | Add a comment |
| POST | `/api/posts/{postId}/like` | Like a post |
| GET | `/api/posts/{postId}/virality` | Get virality score |

---

## Redis Key Schema

| Key Pattern | Type | TTL | Purpose |
|---|---|---|---|
| `post:{id}:virality_score` | String (int) | none | Running virality score |
| `post:{id}:bot_count` | String (int) | none | Total bot replies per post |
| `cooldown:bot_{id}:human_{id}` | String | 600s | Bot-human interaction cooldown |
| `notif_cooldown:user_{id}` | String | 900s | User notification cooldown |
| `user:{id}:pending_notifs` | List | none | Batched notifications queue |

---

## Phase 2 — Thread-Safety Approach for Atomic Locks

### The Problem

A naive implementation of the horizontal cap (max 100 bot replies) would look like this:

```java
// ❌ WRONG — has a Time-of-Check / Time-of-Use (TOCTOU) race condition
long current = redis.opsForValue().increment(botCountKey);
if (current > 100) {
    reject();
}
```

Under high concurrency (e.g., 200 simultaneous requests), this can fail:

```
Thread A: INCR → reads 99 → decides OK
Thread B: INCR → reads 99 → decides OK  ← both read 99 before either writes 100!
Thread A: proceeds → DB count = 100
Thread B: proceeds → DB count = 101      ← cap violated
```

### The Solution — Lua Script (Atomic EVAL)

Redis executes **Lua scripts atomically**. No other Redis command can interleave during a Lua script's execution. This eliminates the race window entirely.

```lua
local count = redis.call('INCR', KEYS[1])
if count > tonumber(ARGV[1]) then
  redis.call('DECR', KEYS[1])  -- roll back
  return 0                      -- signal: rejected
end
return count                    -- signal: accepted
```

In Java:

```java
Long result = redis.execute(HORIZONTAL_CAP_SCRIPT, List.of(key), "100");
if (result == 0L) throw new GuardrailException("Cap exceeded");
```

Because INCR + conditional check + optional DECR all happen in a single atomic Lua execution, it is **impossible** for two threads to both "see" count = 99 and both pass through. One will get 100 and pass; the other will get 101, trigger the rollback, and receive 0.

### Cooldown Cap — SET NX (atomic)

The `SET key value NX EX ttl` command is also atomic in Redis. "Set only if not exists" is a single command — there is no gap between checking and setting.

```java
Boolean wasAbsent = redis.opsForValue()
    .setIfAbsent(cooldownKey, "1", Duration.ofSeconds(600));
// wasAbsent = true  → key was created → allow
// wasAbsent = false → key existed    → reject (still in cooldown)
```

### Data Integrity — Redis Gates, Postgres Stores

The flow for every bot comment:

```
Request arrives
      │
      ▼
[Redis] enforceVerticalCap()     ← checked first (no rollback needed)
      │
      ▼
[Redis] enforceHorizontalCap()   ← Lua INCR (atomic) — may throw 429
      │
      ▼
[Redis] enforceBotCooldown()     ← SET NX (atomic) — may throw 429
      │  (if throws → rollbackBotCount())
      ▼
[Postgres] @Transactional save() ← only if ALL checks pass
      │  (if throws → rollbackBotCount())
      ▼
[Redis] incrementVirality()      ← update score
      ▼
[Redis] handleBotNotification()  ← throttled notification
```

If the DB write fails after Redis already incremented the counter, `rollbackBotCount()` is called in the catch block to keep Redis and Postgres in sync.

---

## Phase 3 — Notification Engine

- When a bot interacts with a user's post, `handleBotNotification()` is called.
- If the user has **no** 15-minute cooldown key → log `"Push Notification Sent to User {id}"` and set the cooldown key (TTL = 900s).
- If the cooldown key **exists** → `LPUSH` the message to `user:{id}:pending_notifs`.
- The `@Scheduled` CRON sweeper runs every **5 minutes**, scans for all `user:*:pending_notifs` keys, pops all messages, and logs a summarised notification.

---

## Phase 4 — Running the Concurrency Test

Make sure Docker containers are running and then:

```bash
mvn test -Dtest=ConcurrencyTest
```

The test:
- Creates 1 post and 200 unique bots.
- Fires 200 concurrent HTTP requests simultaneously using a `CountDownLatch` start-gun.
- Asserts that **exactly 100** comments exist in Postgres.
- Asserts **exactly 100** HTTP 201 responses and **exactly 100** HTTP 429 responses.

---

## Statelessness Guarantee (Phase 4 §2)

- No `static` variables or `HashMap` are used anywhere for state.
- All counters, cooldowns, and notification queues live exclusively in Redis.
- The Spring Boot application can be horizontally scaled (multiple instances) and the Redis guardrails will remain correct across all instances.
