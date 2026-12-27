package com.moldy.moldymarket.chat.config;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class ChatStreamErrorConfigTest {
    @Test void onlySockJsEventSourceErrorDispatchSkipsTheJsonBody() {
        var interceptor = new ChatStreamErrorConfig.StreamErrorInterceptor();
        var req = new MockHttpServletRequest("GET", "/error");
        var res = new MockHttpServletResponse();
        req.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/chat/123/session/eventsource");
        req.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 503);
        res.setContentType("text/event-stream;charset=UTF-8");
        assertThat(interceptor.preHandle(req, res, this)).isTrue();
        req.setDispatcherType(DispatcherType.ERROR);
        assertThat(interceptor.preHandle(req, res, this)).isFalse();
        assertThat(res.getStatus()).isEqualTo(503);
        req.setDispatcherType(DispatcherType.INCLUDE);
        res.setCommitted(true);
        assertThat(interceptor.preHandle(req, res, this)).isFalse();
        res.setCommitted(false);
        res.setContentType("application/json");
        assertThat(interceptor.preHandle(req, res, this)).isTrue();
        req.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/api/v1/users/me");
        res.setContentType("text/event-stream");
        assertThat(interceptor.preHandle(req, res, this)).isTrue();
    }
}
