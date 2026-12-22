package dev.avisnet.next.data

import java.lang.reflect.Modifier
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import okhttp3.Authenticator
import okhttp3.ConnectionSpec
import okhttp3.CookieJar
import okhttp3.OkHttpClient

/** What the port does with its (single) OkHttp client: the policy of the Global Constraints, as measurable settings. */
class OkHttpHttpPortConfigTest {
    private val production get() = OkHttpHttpPort.create().clientForTests
    private val loopback get() = OkHttpHttpPort.createForLoopbackTests().clientForTests

    private fun both(check: (String, OkHttpClient) -> Unit) {
        check("create", production)
        check("createForLoopbackTests", loopback)
    }

    @Test
    fun no_redirects_no_silent_retry() = both { name, client ->
        assertFalse(client.followRedirects, name)
        assertFalse(client.followSslRedirects, name)
        assertFalse(client.retryOnConnectionFailure, name)
    }

    @Test
    fun no_cookies_no_cache_no_authenticator_no_interceptor() = both { name, client ->
        assertSame(CookieJar.NO_COOKIES, client.cookieJar, name)
        assertNull(client.cache, name)
        assertTrue(client.interceptors.isEmpty(), name)
        assertTrue(client.networkInterceptors.isEmpty(), name)
        assertSame(Authenticator.NONE, client.authenticator, name)
        assertSame(Authenticator.NONE, client.proxyAuthenticator, name)
    }

    @Test
    fun default_timeouts_are_the_declared_ones() = both { name, client ->
        assertEquals(10_000, client.connectTimeoutMillis, name)
        assertEquals(30_000, client.readTimeoutMillis, name)
        assertEquals(30_000, client.writeTimeoutMillis, name)
        assertEquals(60_000, client.callTimeoutMillis, name)
    }

    @Test
    fun custom_timeouts_reach_the_client() {
        val timeouts = HttpTimeouts(
            connect = Duration.ofSeconds(3),
            read = Duration.ofSeconds(4),
            write = Duration.ofSeconds(5),
            call = Duration.ofSeconds(6),
        )
        for (client in listOf(OkHttpHttpPort.create(timeouts).clientForTests, OkHttpHttpPort.createForLoopbackTests(timeouts).clientForTests)) {
            assertEquals(3_000, client.connectTimeoutMillis)
            assertEquals(4_000, client.readTimeoutMillis)
            assertEquals(5_000, client.writeTimeoutMillis)
            assertEquals(6_000, client.callTimeoutMillis)
        }
    }

    @Test
    fun the_production_port_has_no_cleartext_spec() {
        assertEquals(listOf(ConnectionSpec.MODERN_TLS), production.connectionSpecs)
        assertFalse(ConnectionSpec.CLEARTEXT in production.connectionSpecs)
    }

    @Test
    fun the_test_port_adds_cleartext() {
        assertEquals(listOf(ConnectionSpec.CLEARTEXT, ConnectionSpec.MODERN_TLS), loopback.connectionSpecs)
    }

    @Test
    fun each_port_has_its_own_single_client() {
        val port = OkHttpHttpPort.create()
        assertSame(port.clientForTests, port.clientForTests)
        assertTrue(port.clientForTests !== OkHttpHttpPort.create().clientForTests)
    }

    @Test
    fun the_response_cap_must_be_positive() {
        assertFailsWith<IllegalArgumentException> { OkHttpHttpPort.create(maxResponseBytes = 0) }
        assertFailsWith<IllegalArgumentException> { OkHttpHttpPort.create(maxResponseBytes = -1) }
        assertFailsWith<IllegalArgumentException> { OkHttpHttpPort.createForLoopbackTests(maxResponseBytes = 0) }
        assertEquals(4 * 1024 * 1024, OkHttpHttpPort.DEFAULT_MAX_RESPONSE_BYTES)
        assertEquals("AVISNet-Next", OkHttpHttpPort.DEFAULT_USER_AGENT)
    }

    // OkHttp reads a timeout of 0 as "no timeout": HttpTimeouts must make that impossible.
    @Test
    fun timeouts_are_never_zero_or_infinite() {
        val defaults = HttpTimeouts()
        assertEquals(Duration.ofSeconds(10), defaults.connect)
        assertEquals(Duration.ofSeconds(30), defaults.read)
        assertEquals(Duration.ofSeconds(30), defaults.write)
        assertEquals(Duration.ofSeconds(60), defaults.call)

        // Zero, negative, below one millisecond (OkHttp rounds it to 0 and refuses it).
        for (bad in listOf(Duration.ZERO, Duration.ofSeconds(-1), Duration.ofNanos(1))) {
            assertFailsWith<IllegalArgumentException>("connect $bad") { HttpTimeouts(connect = bad) }
            assertFailsWith<IllegalArgumentException>("read $bad") { HttpTimeouts(read = bad, call = Duration.ofDays(1)) }
            assertFailsWith<IllegalArgumentException>("write $bad") { HttpTimeouts(write = bad) }
            assertFailsWith<IllegalArgumentException>("call $bad") { HttpTimeouts(call = bad) }
        }
        // More than OkHttp can hold (Int.MAX_VALUE milliseconds), where the other rules are satisfied.
        val tooBig = Duration.ofMillis(Int.MAX_VALUE + 1L)
        assertFailsWith<IllegalArgumentException> { HttpTimeouts(connect = tooBig) }
        assertFailsWith<IllegalArgumentException> { HttpTimeouts(read = tooBig, call = tooBig) }
        assertFailsWith<IllegalArgumentException> { HttpTimeouts(write = tooBig) }
        assertFailsWith<IllegalArgumentException> { HttpTimeouts(call = tooBig) }
        HttpTimeouts(call = Duration.ofMillis(Int.MAX_VALUE.toLong()))
        // The overall timeout covers the read timeout.
        assertFailsWith<IllegalArgumentException> { HttpTimeouts(read = Duration.ofSeconds(30), call = Duration.ofSeconds(29)) }
        HttpTimeouts(read = Duration.ofSeconds(30), call = Duration.ofSeconds(30))
    }

    // F26: `internal` is a compiler rule, not a bytecode one. What the JVM shows as public must
    // not offer a way to change the policy.
    @Test
    fun no_public_member_of_the_port_takes_a_flag_or_okhttp_type() {
        val classes = listOf(OkHttpHttpPort::class.java, OkHttpHttpPort.Companion::class.java)
        val publicApi = classes.flatMap { cls ->
            cls.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && '$' !in it.name }
                .map { Triple(cls, it.name, it.parameterTypes.toList()) } +
                cls.declaredConstructors.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }
                    .map { Triple(cls, "<init>", it.parameterTypes.toList()) }
        }
        val names = publicApi.map { it.second }.toSet()
        // Not vacuous: the members we expect are there.
        assertTrue(names.containsAll(listOf("get", "post", "create")), "$names")
        assertFalse("createForLoopbackTests" in names, "the loopback door is public: $names")
        // The constructor is private: nobody builds a port with their own policy.
        assertTrue(OkHttpHttpPort::class.java.declaredConstructors.none { Modifier.isPublic(it.modifiers) && !it.isSynthetic })

        for ((cls, name, parameters) in publicApi) {
            for (parameter in parameters) {
                val label = "${cls.simpleName}.$name(${parameters.joinToString { it.simpleName }})"
                assertTrue(parameter != Boolean::class.javaPrimitiveType && parameter != Boolean::class.javaObjectType, "$label takes a flag")
                assertFalse(parameter.name.startsWith("okhttp3."), "$label takes an OkHttp type")
            }
        }
        val create = publicApi.single { it.second == "create" }
        assertEquals(listOf(HttpTimeouts::class.java, Int::class.javaPrimitiveType), create.third)

        // The door and the test accessors exist, mangled as `internal` members of this module.
        val companionMethods = OkHttpHttpPort.Companion::class.java.declaredMethods.map { it.name }
        assertTrue(companionMethods.any { it.startsWith("createForLoopbackTests$") }, "$companionMethods")
    }
}
