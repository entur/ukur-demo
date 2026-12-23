/*
 * Licensed under the EUPL, Version 1.2 or – as soon they will be approved by
 * the European Commission - subsequent versions of the EUPL (the "Licence");
 * You may not use this work except in compliance with the Licence.
 * You may obtain a copy of the Licence at:
 *
 *  https://joinup.ec.europa.eu/software/page/eupl
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the Licence is distributed on an "AS IS" basis,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the Licence for the specific language governing permissions and
 * limitations under the Licence.
 */

package org.entur.demo.ukur.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Refuses calls to {@link InternalOnly} endpoints through the public host. Checks the endpoint the request was matched
 * to rather than its path, since the same endpoint can be reached with differently written paths.
 */
@Component
public class InternalOnlyInterceptor implements HandlerInterceptor, WebMvcConfigurer {

    private final Logger logger = LoggerFactory.getLogger(this.getClass());
    private final String publicHost;

    public InternalOnlyInterceptor(@Value("${public.host}") String publicHost) {
        this.publicHost = publicHost;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod method && method.hasMethodAnnotation(InternalOnly.class) && isPublic(request)) {
            logger.warn("Refused a call to {} through the public host", method.getMethod().getName());
            response.setStatus(HttpStatus.FORBIDDEN.value());
            return false;
        }
        return true;
    }

    private boolean isPublic(HttpServletRequest request) {
        //The header rather than getServerName(), which can be taken from X-Forwarded-Host
        String host = StringUtils.substringBefore(request.getHeader(HttpHeaders.HOST), ":");
        return StringUtils.isNotBlank(publicHost) && publicHost.equalsIgnoreCase(host);
    }
}
