package com.credx.dispatchhub.aspect;

import com.credx.dispatchhub.annotation.RateLimited;
import com.credx.dispatchhub.config.RateLimitProperties;
import com.credx.dispatchhub.exception.RateLimitExceededException;
import com.credx.dispatchhub.security.CurrentUser;
import com.credx.dispatchhub.service.RateLimitService;
import io.github.bucket4j.ConsumptionProbe;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * Enforces {@link RateLimited} on annotated controller methods.
 *
 * <p>No explicit {@code @Order}: Spring Security's method interceptor runs
 * ahead of ordinary AOP advice, so by the time this advice fires the request
 * is authenticated and {@link CurrentUser#id()} is populated. Ordering this
 * aspect earlier would break that and throw IllegalStateException instead of
 * 401 for anonymous callers.
 */
@Aspect
@Component
@RequiredArgsConstructor
@Slf4j
public class RateLimitAspect {

    private final RateLimitService rateLimitService;
    private final RateLimitProperties properties;
    private final CurrentUser currentUser;

    @Around("@annotation(rateLimited)")
    public Object enforce(ProceedingJoinPoint joinPoint, RateLimited rateLimited) throws Throwable {
        if (!properties.isEnabled()) {
            return joinPoint.proceed();
        }

        Long userId = currentUser.id();
        ConsumptionProbe probe = rateLimitService.tryConsume(rateLimited.key(), userId);

        if (!probe.isConsumed()) {
            long retryAfterSeconds = Math.max(
                    1, TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()));
            log.debug("Rate limit hit: key={} userId={} retryAfter={}s",
                    rateLimited.key(), userId, retryAfterSeconds);
            throw new RateLimitExceededException(retryAfterSeconds);
        }

        return joinPoint.proceed();
    }
}
