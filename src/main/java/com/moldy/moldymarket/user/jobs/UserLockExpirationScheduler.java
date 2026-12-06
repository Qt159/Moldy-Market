package com.moldy.moldymarket.user.jobs;

import com.moldy.moldymarket.user.repository.UserRepository;
import com.moldy.moldymarket.user.service.AdminUserService;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class UserLockExpirationScheduler {
    static int BATCH_SIZE = 100;
    UserRepository userRepository;
    AdminUserService adminUserService;

    @Scheduled(fixedDelayString = "${user.lock-expiration.interval-ms:60000}")
    public void unlockExpired(){
        List<UUID> ids;

        do{
            ids = userRepository.findExpiredLockIds(Instant.now(), PageRequest.of(0, BATCH_SIZE));
            int unlocked = 0;
            for(UUID id : ids){
                try{
                    if(adminUserService.autoUnlockIfExpired(id)) unlocked++;
                }catch (RuntimeException ex){
                    log.warn("Auto-unlock failed for user{}", id, ex);
                }
            }
            if(unlocked == 0) break;
        }
        while(ids.size() == BATCH_SIZE);
    }
}
