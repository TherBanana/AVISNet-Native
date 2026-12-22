package dev.avisnet.next.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PinSignerTest {
    @Test
    fun signs_known_vector() {
        assertEquals(
            "ZXg+Sf74jjQ1XGRDCUz+7/C66ovod3l44ibwzjWsiGRbsiU5UslVakKefmqZF8vDZRyX6cTw81r4WSYNeeJBQA==",
            PinSigner.sign("1234", "20260101120000000"),
        )
    }

    @Test
    fun uses_utf8_for_non_ascii_pin() {
        assertEquals(
            "5/5n42761K6t5DVkWnCKN6+J2RmHMx+8XZcwTJoURuK2AIqEtsrU27c+gvQsjaO1SK0spNdA+Ex1l2HOeKRPhg==",
            PinSigner.sign("pàss€😀", "20261218093005007"),
        )
    }

    @Test
    fun empty_pin_hashes_only_timestamp() {
        assertEquals(
            "HALlVnpi8rMDX9YtHnq2HJMPamUc0pyopeDgcH67PKeyhO3eP78sia7hm9LRu2Ip7sCKVM43rze8l9MGiaZPZg==",
            PinSigner.sign("", "20260101000000000"),
        )
    }

    @Test
    fun output_is_88_chars_ending_with_double_padding() {
        val signed = PinSigner.sign("1234", "20260101120000000")
        assertEquals(88, signed.length)
        assertTrue(signed.endsWith("=="))
    }

    @Test
    fun sha512Base64_matches_documented_vector() {
        assertEquals(
            "ZXg+Sf74jjQ1XGRDCUz+7/C66ovod3l44ibwzjWsiGRbsiU5UslVakKefmqZF8vDZRyX6cTw81r4WSYNeeJBQA==",
            sha512Base64("1234" + "20260101120000000"),
        )
    }
}
