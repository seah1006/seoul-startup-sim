package com.seah.startupsim.common;

import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** MVC가 처리하는 예외의 종류를 관찰하되 기존 응답 처리기에는 관여하지 않는다. */
@Configuration
class ServerErrorObservation implements WebMvcConfigurer {
    static final String FAILURE = ServerErrorObservation.class.getName() + ".failure";

    @Override
    public void extendHandlerExceptionResolvers(List<HandlerExceptionResolver> resolvers) {
        resolvers.addFirst((request, response, handler, exception) -> {
            request.setAttribute(FAILURE, exception);
            return null;
        });
    }
}
