package com.grid07.service;

import com.grid07.entity.Bot;
import com.grid07.entity.User;
import com.grid07.repository.BotRepository;
import com.grid07.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SeedService {

    private final UserRepository userRepository;
    private final BotRepository  botRepository;

    @Transactional
    public User createUser(String username, boolean isPremium) {
        return userRepository.save(
            User.builder().username(username).isPremium(isPremium).build()
        );
    }

    @Transactional
    public Bot createBot(String name, String personaDescription) {
        return botRepository.save(
            Bot.builder().name(name).personaDescription(personaDescription).build()
        );
    }
}
