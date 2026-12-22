package dev.avisnet.next.data

import dev.avisnet.next.protocol.DevicePlatform
import dev.avisnet.next.protocol.DeviceRegistration
import dev.avisnet.next.protocol.ServerStateChange
import dev.avisnet.next.protocol.TransportException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * The registration of the push token (`SetDeviceID`, dialect B): a write behind its own switch. Against a `FakeHttp` only.
 * The switch and the no-retry rules are in `WriteGuardsTest`; here the behaviour of the repository itself.
 */
@OptIn(ServerStateChange::class)
class DeviceRepositoryTest {
    private companion object {
        const val SERVER_TEXT = "Token non accettato"
    }

    @Test
    fun not_logged_in_is_NotLoggedIn_even_with_writes_enabled() = guarded {
        val env = WriteEnv(store = InMemorySessionStore(), booking = true, device = true)

        assertEquals(DataResult.Failure(DataError.NotLoggedIn), env.devices.register(DEVICE))
        assertEquals(0, env.http.calls.size, "not even the handshake")
    }

    @Test
    fun application_error_is_ServerMessage() = guarded {
        for ((reply, expected) in listOf(
            simpleReply(ok = false, error = SERVER_TEXT) to DataError.ServerMessage(SERVER_TEXT),
            simpleReply(ok = false, error = null) to DataError.ServerMessage(null),
        )) {
            val env = WriteEnv(device = true)
            env.read.warmUp()
            env.http.enqueue(env.deviceUrl, reply)

            assertEquals(DataResult.Failure(expected), env.devices.register(DEVICE))
            assertEquals(1, env.http.callsTo(env.deviceUrl).size, "a refusal is not retried")
        }
    }

    @Test
    fun a_reply_that_is_not_valid_is_ProtocolChanged() = guarded {
        val env = WriteEnv(device = true)
        env.read.warmUp()
        env.http.enqueue(env.deviceUrl, "not an envelope")

        assertEquals(DataResult.Failure(DataError.ProtocolChanged), env.devices.register(DEVICE))
    }

    @Test
    fun the_optional_fields_go_out_as_null() = guarded {
        val env = WriteEnv(device = true)
        env.read.warmUp()
        env.http.enqueue(env.deviceUrl, simpleReply(ok = true))
        val bare = DeviceRegistration("TOKEN-SYNTH-2", installationId = null, platform = DevicePlatform.ANDROID, appVersion = "1046", hasNotificationPermission = false, ignoresBatteryOptimization = null)

        assertEquals(DataResult.Success(Unit), env.devices.register(bare))

        val sent = sentFields(env.read.requestsSinceWarmUp.single())
        assertEquals(JsonNull, sent["UUID"])
        assertEquals(JsonNull, sent["IgnoreBatteryOptimization"])
        assertEquals(JsonPrimitive(false), sent["HasNotificationsPermission"])
    }

    @Test
    fun toString_of_the_registration_is_not_logged_by_the_result() = guarded {
        // The token and the installation id identify the device: they are in no result, error or toString.
        val env = WriteEnv(device = true)
        env.read.warmUp()
        env.http.enqueue(env.deviceUrl, simpleReply(ok = true))
        env.http.enqueue(env.deviceUrl, simpleReply(ok = false, error = "Rifiutato $DEVICE_TOKEN"))
        env.http.enqueueFailure(env.deviceUrl, TransportException(null, "https://example.test/avis/x"))

        val results = listOf(env.devices.register(DEVICE), env.devices.register(DEVICE), env.devices.register(DEVICE))

        assertEquals("DeviceRegistration(***)", DEVICE.toString())
        for (result in results) {
            for (secret in listOf(DEVICE_TOKEN, DEVICE_INSTALLATION, TEST_SALTED)) {
                assertFalse(secret in result.toString(), "$result prints '$secret'")
            }
        }
        assertEquals("DataResult.Success(***)", results[0].toString())
        assertEquals("Failure(error=ServerMessage(***))", results[1].toString())
    }

    @Test
    fun the_repository_holds_only_the_access_the_config_and_its_lock() {
        val fields = instanceFields(DeviceRepository::class.java).map { it.type }
        assertEquals(setOf(SignedAccess::class.java, DataConfig::class.java, Mutex::class.java), fields.toSet())
        assertEquals(3, fields.size)
        assertTrue(instanceFields(DeviceRepository::class.java).none { it.type == String::class.java }, "no text is kept")
    }

    @Test
    fun the_public_surface_is_one_suspend_function_returning_DataResult() {
        val methods = publicApiMethods(DeviceRepository::class.java)
        assertEquals(listOf("register"), methods.map { it.name })
        assertTrue(isSuspend(methods.single()))
        assertEquals(DataResult::class.java, rawClass(suspendResultType(methods.single())))
    }
}
