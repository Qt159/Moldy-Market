package com.moldy.moldymarket.appraisal.assignment.service;

import com.moldy.moldymarket.chat.dto.request.StartConversationRequest;
import com.moldy.moldymarket.chat.service.ConversationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.UUID;


@Service
@RequiredArgsConstructor
public class AppraisalConversationService {

    private final ConversationService conversationService;

    
    public UUID createConversation(UUID sellerId, UUID appraiserId) {
        // start or get 
        var request = new StartConversationRequest(appraiserId);
        var conversationResponse = conversationService.startOrGetConversation(sellerId, request);
        return conversationResponse.id();
    }
}
