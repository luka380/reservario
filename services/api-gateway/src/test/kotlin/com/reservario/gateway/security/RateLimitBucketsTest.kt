package com.reservario.gateway.security

import com.reservario.gateway.security.RateLimitFilter.Buckets.API_LIMIT
import com.reservario.gateway.security.RateLimitFilter.Buckets.AUTH_LIMIT
import com.reservario.gateway.security.RateLimitFilter.Buckets.BOOKING_LIMIT
import com.reservario.gateway.security.RateLimitFilter.Buckets.LOOKUP_LIMIT
import com.reservario.gateway.security.RateLimitFilter.Buckets.bucketFor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A rate limit that matches no route is worse than none: it looks like protection and is not.
 *
 * These assertions use the paths the controllers actually serve, so renaming a route and
 * leaving the limiter behind fails here instead of in production.
 */
class RateLimitBucketsTest {
    private val restaurant = "11111111-1111-7111-8111-111111111111"

    @Test
    fun `signing in is held far tighter than everything else`() {
        assertEquals("auth" to AUTH_LIMIT, bucketFor("/api/auth/login", "POST"))
        assertEquals("auth" to AUTH_LIMIT, bucketFor("/api/auth/register", "POST"))
        assertEquals("auth" to AUTH_LIMIT, bucketFor("/api/auth/password/forgotten", "POST"))
        assertEquals("auth" to AUTH_LIMIT, bucketFor("/api/auth/email/send-link", "POST"))
        assertEquals("auth" to AUTH_LIMIT, bucketFor("/api/auth/email/change", "POST"))
        assertEquals("api" to API_LIMIT, bucketFor("/api/auth/refresh", "POST"))
    }

    @Test
    fun `asking whether a code or an address exists is held down too`() {
        assertEquals("lookup" to LOOKUP_LIMIT, bucketFor("/api/reservations/lookup", "POST"))
        assertEquals("lookup" to LOOKUP_LIMIT, bucketFor("/api/restaurants/$restaurant/users/lookup", "POST"))
        assertEquals("lookup" to LOOKUP_LIMIT, bucketFor("/api/auth/email/verify", "POST"))
    }

    @Test
    fun `booking has its own limit on the route the gateway really serves`() {
        assertEquals("booking" to BOOKING_LIMIT, bucketFor("/api/restaurants/$restaurant/reservations", "POST"))
        assertEquals("booking" to BOOKING_LIMIT, bucketFor("/api/restaurants/$restaurant/holds", "POST"))
    }

    @Test
    fun `listing reservations is a read and is not held to the booking limit`() {
        assertEquals("api" to API_LIMIT, bucketFor("/api/restaurants/$restaurant/reservations", "GET"))
    }

    @Test
    fun `a route that merely looks like booking does not borrow its limit`() {
        assertEquals("api" to API_LIMIT, bucketFor("/api/restaurants/$restaurant/reservations/abc/seat", "POST"))
    }

    @Test
    fun `everything else under the api falls in the general bucket`() {
        assertEquals("api" to API_LIMIT, bucketFor("/api/restaurants/$restaurant/sessions", "POST"))
        assertEquals("api" to API_LIMIT, bucketFor("/api/notifications", "GET"))
    }

    @Test
    fun `health checks and metrics are not counted`() {
        assertNull(bucketFor("/actuator/health", "GET"))
        assertNull(bucketFor("/actuator/prometheus", "GET"))
    }
}
