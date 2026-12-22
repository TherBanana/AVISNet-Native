package dev.avisnet.next.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrackerTest {
    private val fullTracker = """
        {
          "trackerStatus": 1,
          "trackerMessage": "all good",
          "avisNetMobile": {
            "appStatus": 1,
            "appMessage": "app ok",
            "appMinimumVersion": 12,
            "appSuggestedVersion": 15,
            "provinces": [
              {
                "provinceId": "XX",
                "provinceName": "Provincia Uno",
                "provinceName_de-DE": "Provinz Eins",
                "provinceName_en-GB": "Province One",
                "provinceWebServiceRoot": "https://example.test/avis/",
                "provinceLicenseStatus": 1
              },
              {
                "provinceId": "YY",
                "provinceName": "Provincia Due",
                "provinceWebServiceRoot": "https://example.test/other",
                "provinceLicenseStatus": 2
              }
            ]
          }
        }
    """.trimIndent()

    @Test
    fun parses_full_tracker() {
        val info = TrackerParser.parse(fullTracker)

        assertEquals(1, info.trackerStatus)
        assertEquals("all good", info.trackerMessage)
        assertEquals(1, info.appStatus)
        assertEquals("app ok", info.appMessage)
        assertEquals(12, info.appMinimumVersion)
        assertEquals(15, info.appSuggestedVersion)
        assertEquals(2, info.provinces.size)
        assertEquals(
            Province(
                id = "XX",
                name = "Provincia Uno",
                localizedNames = mapOf("de-DE" to "Provinz Eins", "en-GB" to "Province One"),
                webServiceRoot = "https://example.test/avis/",
                licenseStatus = 1,
            ),
            info.provinces[0],
        )
        assertEquals(
            Province("YY", "Provincia Due", emptyMap(), "https://example.test/other", 2),
            info.provinces[1],
        )
    }

    @Test
    fun accepts_numeric_strings_for_ints() {
        val info = TrackerParser.parse(
            """
            {"trackerStatus":"1","avisNetMobile":{"appStatus":"1","appMinimumVersion":"12","appSuggestedVersion":" 15 ",
              "provinces":[{"provinceId":"XX","provinceWebServiceRoot":"https://example.test/avis/","provinceLicenseStatus":"3"}]}}
            """.trimIndent(),
        )

        assertEquals(1, info.trackerStatus)
        assertEquals(1, info.appStatus)
        assertEquals(12, info.appMinimumVersion)
        assertEquals(15, info.appSuggestedVersion)
        assertEquals(3, info.provinces.single().licenseStatus)
    }

    @Test
    fun missing_optional_fields_use_defaults() {
        val info = TrackerParser.parse(
            """
            {"avisNetMobile":{"provinces":[{"provinceId":"XX","provinceWebServiceRoot":"https://example.test/avis/"}]}}
            """.trimIndent(),
        )

        assertEquals(0, info.trackerStatus)
        assertNull(info.trackerMessage)
        assertEquals(0, info.appStatus)
        assertNull(info.appMessage)
        assertNull(info.appMinimumVersion)
        assertNull(info.appSuggestedVersion)
        val province = info.provinces.single()
        assertEquals("XX", province.name) // no provinceName: falls back to the id
        assertEquals(emptyMap(), province.localizedNames)
        assertEquals(0, province.licenseStatus)

        val empty = TrackerParser.parse("{}")
        assertEquals(0, empty.trackerStatus)
        assertEquals(emptyList(), empty.provinces)
    }

    @Test
    fun blank_provinceName_falls_back_to_the_id() {
        val info = TrackerParser.parse(
            """
            {"avisNetMobile":{"provinces":[
              {"provinceId":"XX","provinceName":"","provinceWebServiceRoot":"https://example.test/a/"},
              {"provinceId":"YY","provinceName":"   ","provinceWebServiceRoot":"https://example.test/b/"},
              {"provinceId":"ZZ","provinceName":null,"provinceWebServiceRoot":"https://example.test/c/"}
            ]}}
            """.trimIndent(),
        )

        assertEquals(listOf("XX", "YY", "ZZ"), info.provinces.map { it.name })
    }

    @Test
    fun missing_provinceId_is_Malformed() {
        val body = """
            {"trackerStatus":1,"avisNetMobile":{"appStatus":1,
              "provinces":[{"provinceName":"Senza id","provinceWebServiceRoot":"https://example.test/avis/"}]}}
        """.trimIndent()

        assertFailsWith<MalformedResponseException> { TrackerParser.parse(body) }
    }

    @Test
    fun missing_provinceWebServiceRoot_is_Malformed() {
        val body = """
            {"trackerStatus":1,"avisNetMobile":{"appStatus":1,"provinces":[{"provinceId":"XX"}]}}
        """.trimIndent()

        assertFailsWith<MalformedResponseException> { TrackerParser.parse(body) }
    }

    @Test
    fun invalid_json_is_Malformed_without_echoing_the_body() {
        val secret = "SENSITIVE-TEXT"
        for (body in listOf("not json $secret", "[1,2]", """{"trackerStatus":""", "")) {
            val e = assertFailsWith<MalformedResponseException> { TrackerParser.parse(body) }
            assertFalse(e.message.orEmpty().contains(secret))
            assertNull(e.cause)
        }
    }

    @Test
    fun routing_and_app_flags() {
        val ok = TrackerParser.parse(fullTracker)
        assertTrue(ok.isRoutingAvailable)
        assertTrue(ok.isAppEnabled)

        val down = TrackerParser.parse("""{"trackerStatus":2,"trackerMessage":"maintenance","avisNetMobile":{"appStatus":1}}""")
        assertFalse(down.isRoutingAvailable)
        assertTrue(down.isAppEnabled)

        val disabled = TrackerParser.parse("""{"trackerStatus":"1","avisNetMobile":{"appStatus":0,"appMessage":"off"}}""")
        assertTrue(disabled.isRoutingAvailable)
        assertFalse(disabled.isAppEnabled)
    }
}
