package com.moldy.moldymarket.config;

import com.moldy.moldymarket.common.exception.AppException;
import com.moldy.moldymarket.common.exception.ErrorCode;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;
import java.util.Set;

@Configuration
public class PaginationConfig implements WebMvcConfigurer {

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;

    public static Pageable validateSort(Pageable pageable, String... allowedFields) {
        Set<String> fields = Set.of(allowedFields);
        for (var order : pageable.getSort()) {
            if (!fields.contains(order.getProperty())) {
                throw new AppException(ErrorCode.INVALID_REQUEST, "Unsupported sort field");
            }
        }
        return pageable;
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        PageableHandlerMethodArgumentResolver resolver = new PageableHandlerMethodArgumentResolver();

        // Client gửi ?page = 1 là trang đầu
        resolver.setOneIndexedParameters(true);

        // Giới hạn size, tránh request ?size=99999
        resolver.setMaxPageSize(MAX_PAGE_SIZE);

        // Default nếu không gửi page/size
        resolver.setFallbackPageable(PageRequest.of(0, DEFAULT_PAGE_SIZE));

        resolvers.add(resolver);
    }
}
