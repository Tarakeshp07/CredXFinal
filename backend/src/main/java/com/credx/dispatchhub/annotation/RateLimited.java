package com.credx.dispatchhub.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a controller method as rate limited per authenticated user.
 *
 * <p>Enforced by {@code aspect.RateLimitAspect}. Exceeding the limit yields a
 * 429 with a {@code Retry-After} header via the RateLimitExceededException
 * handler in GlobalExceptionHandler.
 *
 * <p>{@link #key()} names the bucket family, so two annotated endpoints get
 * independent budgets rather than sharing one.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RateLimited {

    String key() default "default";
}
