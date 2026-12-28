package br.com.brunno.shared.http

import java.lang.annotation.Inherited

/**
 * Optional strictly restrictive rate-limit override for a JAX-RS resource
 * class or method. Always evaluated **in addition** to the global default HTTP
 * rate limit (never replaces, weakens or disables it).
 *
 * Scoped per caller (`sub` when authenticated, canonicalized client IP when
 * anonymous), while the global IP and account quotas remain enforced in
 * parallel:
 * - A class-level `@RateLimit` shares one bucket across all methods of that
 *   resource class.
 * - A method-level `@RateLimit` tracks its own bucket for that method.
 * - When declared on both a class and a method, both buckets are enforced.
 *
 * Invalid values (`maxRequests <= 0` or `windowSeconds` outside `1..86400`)
 * fail build-time ArchUnit checks (`ARCH008`) and fail closed with HTTP 500 at
 * runtime.
 */
@Inherited
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class RateLimit(
    val maxRequests: Int,
    val windowSeconds: Int,
)
