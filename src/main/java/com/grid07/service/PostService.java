package com.grid07.service;

import com.grid07.config.AppExceptions.*;
import com.grid07.dto.CreateCommentRequest;
import com.grid07.dto.CreatePostRequest;
import com.grid07.entity.*;
import com.grid07.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;


@Slf4j
@Service
@RequiredArgsConstructor
public class PostService {

    private final PostRepository       postRepository;
    private final CommentRepository    commentRepository;
    private final LikeRepository       likeRepository;
    private final UserRepository       userRepository;
    private final BotRepository        botRepository;
    private final RedisGuardrailService guardrail;


    @Transactional
    public Post createPost(CreatePostRequest req) {
        // Validate that the author exists
        validateAuthor(req.getAuthorId(), req.getAuthorType());

        Post post = Post.builder()
                .authorId(req.getAuthorId())
                .authorType(req.getAuthorType())
                .content(req.getContent())
                .build();

        Post saved = postRepository.save(post);
        log.info("Post created: id={} by {} {}", saved.getId(), saved.getAuthorType(), saved.getAuthorId());
        return saved;
    }

    @Transactional
    public Comment addComment(Long postId, CreateCommentRequest req) {
        // Ensure the post exists
        Post post = postRepository.findById(postId)
                .orElseThrow(() -> new ResourceNotFoundException("Post not found: " + postId));

        // Validate author exists
        validateAuthor(req.getAuthorId(), req.getAuthorType());

        if (req.getAuthorType() == Post.AuthorType.BOT) {
            return addBotComment(post, req);
        } else {
            return addHumanComment(post, req);
        }
    }


    private Comment addBotComment(Post post, CreateCommentRequest req) {
        Long postId = post.getId();


        guardrail.enforceVerticalCap(req.getDepthLevel());

        guardrail.enforceHorizontalCap(postId);

        if (req.getTargetUserId() != null) {
            try {
                guardrail.enforceBotCooldown(req.getAuthorId(), req.getTargetUserId());
            } catch (Exception ex) {
                guardrail.rollbackBotCount(postId);
                throw ex;
            }
        }


        Comment comment;
        try {
            comment = commentRepository.save(
                Comment.builder()
                    .postId(postId)
                    .authorId(req.getAuthorId())
                    .authorType(Post.AuthorType.BOT)
                    .content(req.getContent())
                    .depthLevel(req.getDepthLevel())
                    .build()
            );
        } catch (Exception ex) {
             guardrail.rollbackBotCount(postId);
            throw ex;
        }

        guardrail.incrementViralityForBotReply(postId);


        if (req.getTargetUserId() != null) {
            botRepository.findById(req.getAuthorId()).ifPresent(bot ->
                guardrail.handleBotNotification(req.getTargetUserId(), bot.getName(), postId)
            );
        }

        log.info("Bot comment saved: post={} depth={} botId={}",
                postId, req.getDepthLevel(), req.getAuthorId());
        return comment;
    }


    private Comment addHumanComment(Post post, CreateCommentRequest req) {
        Comment comment = commentRepository.save(
            Comment.builder()
                .postId(post.getId())
                .authorId(req.getAuthorId())
                .authorType(Post.AuthorType.USER)
                .content(req.getContent())
                .depthLevel(req.getDepthLevel())
                .build()
        );

        guardrail.incrementViralityForHumanComment(post.getId());
        log.info("Human comment saved: post={} userId={}", post.getId(), req.getAuthorId());
        return comment;
    }


    @Transactional
    public void likePost(Long postId, Long userId) {
        postRepository.findById(postId)
                .orElseThrow(() -> new ResourceNotFoundException("Post not found: " + postId));

        userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));

        // Prevent double-like
        if (likeRepository.findByPostIdAndUserId(postId, userId).isPresent()) {
            throw new DuplicateActionException("User " + userId + " already liked post " + postId);
        }

        likeRepository.save(Like.builder().postId(postId).userId(userId).build());

        // Update virality score in Redis
        guardrail.incrementViralityForHumanLike(postId);

        log.info("Post {} liked by user {}", postId, userId);
    }


    private void validateAuthor(Long authorId, Post.AuthorType type) {
        if (type == Post.AuthorType.USER) {
            userRepository.findById(authorId)
                    .orElseThrow(() -> new ResourceNotFoundException("User not found: " + authorId));
        } else {
            botRepository.findById(authorId)
                    .orElseThrow(() -> new ResourceNotFoundException("Bot not found: " + authorId));
        }
    }

    public long getViralityScore(Long postId) {
        return guardrail.getViralityScore(postId);
    }
}
