package com.moldy.moldymarket.chat.config;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.regex.Pattern;

@Configuration
public class ChatStreamErrorConfig implements WebMvcConfigurer {
    private static final Pattern EVENT_SOURCE = Pattern.compile("/chat/[^/]+/[^/]+/eventsource");

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new StreamErrorInterceptor());
    }

    // After a SockJS client disconnects Tomcat can dispatch /error with the old SSE
    // content type. A JSON error body cannot be appended to that stream.
    static class StreamErrorInterceptor implements HandlerInterceptor {
        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
            // Tomcat includes the error page instead of forwarding once bytes have been sent.
            boolean includedError = request.getDispatcherType() == DispatcherType.INCLUDE
                    && request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) != null;
            if (request.getDispatcherType() != DispatcherType.ERROR && !includedError) return true;
            Object path = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
            if (path == null && includedError) path = request.getRequestURI();
            if (!(path instanceof String uri) || !uri.startsWith(request.getContextPath())
                    || !EVENT_SOURCE.matcher(uri.substring(request.getContextPath().length())).matches()) return true;
            String type = response.getContentType();
            if (type == null || !"text/event-stream".equalsIgnoreCase(type.split(";", 2)[0].trim())) return true;
            // Preserve the container's error status without starting a second response.
            if (!response.isCommitted() && request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) instanceof Integer status) {
                response.setStatus(status);
            }
            return false;
        }
    }
}
