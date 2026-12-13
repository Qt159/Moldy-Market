package com.moldy.moldymarket.chat.dto.request;


import com.moldy.moldymarket.chat.enums.MessageType;
import com.moldy.moldymarket.common.validation.ExternalMediaUrl;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record SendMessageRequest(
        @NotNull MessageType type,
        @Size(max = 4000) String content,
        @Size(max = 4000) @ExternalMediaUrl(allowLocalStorage = true) String attachmentUrl
        ) {

}
