package com.avgspeed.companion

import com.avgspeed.companion.data.FuelEconomyGovParser
import com.avgspeed.companion.data.FuelEconomyGovProvider
import com.avgspeed.companion.data.HttpFetcher
import com.avgspeed.companion.data.LookupException
import com.avgspeed.companion.data.LookupFailure
import com.avgspeed.companion.data.UrlConnectionFetcher
import com.avgspeed.companion.data.VehicleJson
import com.avgspeed.companion.domain.CalibrationEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Parsing, provider logic and local storage of reference data. The JSON samples below are written
 * by hand following the documented FuelEconomy.gov structure; they are NOT recordings of the live
 * service (it was returning "down for maintenance" while this was developed). No test here uses the
 * network. Robolectric supplies the real org.json implementation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VehicleLookupTest {
    private fun failureOf(block: () -> Unit): LookupFailure {
        try {
            block()
        } catch (e: LookupException) {
            return e.failure
        }
        fail("expected a LookupException")
        throw IllegalStateException()
    }

    private val vehicleJson = """
        {"id":"12345","make":"Peugeot","model":"505","year":1995,"comb08":22,"city08":19,"highway08":27,
         "fuelType1":"Regular Gasoline","trany":"Manual 5-spd","cylinders":4,"displ":2.2,"atvType":null}
    """.trimIndent()

    // ---- menus

    @Test
    fun `a menu with several items is read`() {
        val items = FuelEconomyGovParser.menu("""{"menuItem":[{"text":"505","value":"505"},{"text":"504","value":"504"}]}""")
        assertEquals(listOf("505", "504"), items.map { it.text })
    }

    @Test
    fun `a menu with a single item arrives as an object`() {
        val items = FuelEconomyGovParser.menu("""{"menuItem":{"text":"Manual 5-spd","value":"12345"}}""")
        assertEquals(1, items.size)
        assertEquals("12345", items[0].value)
    }

    @Test
    fun `empty menus and incomplete items give an empty list`() {
        assertTrue(FuelEconomyGovParser.menu("{}").isEmpty())
        assertTrue(FuelEconomyGovParser.menu("""{"menuItem":null}""").isEmpty())
        assertTrue(FuelEconomyGovParser.menu("""{"menuItem":[]}""").isEmpty())
        assertTrue(FuelEconomyGovParser.menu("""{"menuItem":"x"}""").isEmpty())
        assertEquals(
            listOf("ok"),
            FuelEconomyGovParser.menu("""{"menuItem":[{"text":"","value":"1"},{"text":"a"},{"text":"ok","value":"2"}]}""").map { it.text },
        )
    }

    @Test
    fun `invalid menu text is reported as a bad response`() {
        for (bad in listOf("", "not json", "[1,2]", "<html>down</html>", "{\"menuItem\":[")) {
            assertEquals(bad, LookupFailure.BAD_RESPONSE, failureOf { FuelEconomyGovParser.menu(bad) })
        }
    }

    // ---- vehicle records

    @Test
    fun `a vehicle record is converted to litres per 100 km`() {
        val data = FuelEconomyGovParser.vehicle(vehicleJson, 1234L)
        assertEquals("fueleconomy.gov", data.provider)
        assertEquals("12345", data.vehicleId)
        assertEquals(1995, data.year)
        assertEquals(235.2145833 / 22, data.combinedLPer100Km!!, 1e-6)
        assertEquals(235.2145833 / 19, data.cityLPer100Km!!, 1e-6)
        assertEquals(235.2145833 / 27, data.highwayLPer100Km!!, 1e-6)
        assertEquals("Regular Gasoline", data.fuelType)
        assertEquals("Manual 5-spd", data.transmission)
        assertEquals(1234L, data.fetchedAtMillis)
        assertTrue(data.label, data.label.contains("Peugeot 505"))
        assertTrue(data.label, data.label.contains("4 cyl 2.2 L"))
        assertNotNull(data.cityHighwayRatio)
    }

    @Test
    fun `numbers given as text and partly missing figures are accepted`() {
        val data = FuelEconomyGovParser.vehicle(
            """{"id":"7","make":"A","model":"B","year":"2001","comb08":"30","city08":"0","highway08":null}""", 0L,
        )
        assertEquals(235.2145833 / 30, data.combinedLPer100Km!!, 1e-6)
        assertNull(data.cityLPer100Km)
        assertNull(data.highwayLPer100Km)
        assertNull(data.cityHighwayRatio)
    }

    @Test
    fun `records without any consumption or identity are rejected`() {
        assertEquals(
            LookupFailure.BAD_RESPONSE,
            failureOf { FuelEconomyGovParser.vehicle("""{"id":"1","make":"A","model":"B"}""", 0L) },
        )
        assertEquals(
            LookupFailure.BAD_RESPONSE,
            failureOf { FuelEconomyGovParser.vehicle("""{"id":"1","make":"A","model":"B","comb08":0,"city08":-3}""", 0L) },
        )
        assertEquals(
            LookupFailure.BAD_RESPONSE,
            failureOf { FuelEconomyGovParser.vehicle("""{"make":"A","model":"B","comb08":20}""", 0L) },
        )
        assertEquals(LookupFailure.BAD_RESPONSE, failureOf { FuelEconomyGovParser.vehicle("nope", 0L) })
        assertEquals(LookupFailure.BAD_RESPONSE, failureOf { FuelEconomyGovParser.vehicle("", 0L) })
    }

    @Test
    fun `electric and plug in vehicles are not supported`() {
        assertEquals(
            LookupFailure.UNSUPPORTED,
            failureOf {
                FuelEconomyGovParser.vehicle(
                    """{"id":"1","make":"A","model":"B","comb08":110,"fuelType1":"Electricity","atvType":"EV"}""", 0L,
                )
            },
        )
        assertEquals(
            LookupFailure.UNSUPPORTED,
            failureOf {
                FuelEconomyGovParser.vehicle(
                    """{"id":"1","make":"A","model":"B","comb08":40,"fuelType1":"Regular Gasoline","atvType":"Plug-in Hybrid"}""", 0L,
                )
            },
        )
    }

    // ---- provider with a fake network

    private class FakeFetcher(private val answers: Map<String, String>) : HttpFetcher {
        val requested = ArrayList<String>()
        override fun get(url: String): String {
            requested.add(url)
            return answers[url] ?: throw LookupException(LookupFailure.NOT_FOUND, "404")
        }
    }

    private val base = "https://x/ws/rest"

    @Test
    fun `variants are found by make and model and listed with their ids`() {
        val fetcher = FakeFetcher(
            mapOf(
                "$base/vehicle/menu/model?year=1995&make=Land+Rover" to
                    """{"menuItem":[{"text":"Discovery","value":"Discovery"},{"text":"Range Rover","value":"Range Rover"}]}""",
                "$base/vehicle/menu/options?year=1995&make=Land+Rover&model=Discovery" to
                    """{"menuItem":[{"text":"Auto 4-spd","value":"111"},{"text":"Manual 5-spd","value":"112"}]}""",
            ),
        )
        val variants = FuelEconomyGovProvider(fetcher, base).variants(1995, " Land Rover ", "discovery")
        assertEquals(listOf("111", "112"), variants.map { it.id })
        assertEquals("Discovery: Auto 4-spd", variants[0].text)
        assertEquals(2, fetcher.requested.size)
    }

    @Test
    fun `a partial model name matches too and the number of requests stays small`() {
        val models = (1..10).joinToString(",") { """{"text":"Model $it","value":"m$it"}""" }
        val answers = HashMap<String, String>()
        answers["$base/vehicle/menu/model?year=2000&make=Ford"] = """{"menuItem":[$models]}"""
        for (i in 1..10) {
            answers["$base/vehicle/menu/options?year=2000&make=Ford&model=Model+$i"] =
                """{"menuItem":[{"text":"o","value":"${i}01"}]}"""
        }
        val fetcher = FakeFetcher(answers)
        val variants = FuelEconomyGovProvider(fetcher, base).variants(2000, "Ford", "model")
        assertEquals(3, variants.size)
        assertEquals(4, fetcher.requested.size) // one models menu + three options, never all ten
    }

    @Test
    fun `no matching model or make means not found`() {
        val provider = FuelEconomyGovProvider(
            FakeFetcher(mapOf("$base/vehicle/menu/model?year=1980&make=Peugeot" to """{"menuItem":[{"text":"505","value":"505"}]}""")),
            base,
        )
        assertEquals(LookupFailure.NOT_FOUND, failureOf { provider.variants(1980, "Peugeot", "504") })
        assertEquals(LookupFailure.NOT_FOUND, failureOf { provider.variants(1980, "Peugeot", "") })
        assertEquals(LookupFailure.NOT_FOUND, failureOf { provider.variants(1980, " ", "504") })
        assertEquals(LookupFailure.NOT_FOUND, failureOf { provider.variants(1980, "Trabant", "601") })
    }

    @Test
    fun `network failures pass through unchanged`() {
        for (failure in listOf(LookupFailure.OFFLINE, LookupFailure.TIMEOUT, LookupFailure.HTTP_ERROR)) {
            val provider = FuelEconomyGovProvider({ throw LookupException(failure) }, base)
            assertEquals(failure, failureOf { provider.variants(2000, "Ford", "Focus") })
            assertEquals(failure, failureOf { provider.details("123", 0L) })
        }
    }

    @Test
    fun `details ask for one record and reject unsafe ids`() {
        val fetcher = FakeFetcher(mapOf("$base/vehicle/12345" to vehicleJson))
        val provider = FuelEconomyGovProvider(fetcher, base)
        assertEquals("12345", provider.details("12345", 5L).vehicleId)
        assertEquals(listOf("$base/vehicle/12345"), fetcher.requested)
        for (bad in listOf("", "12 3", "../x", "1?x=2", "abc")) {
            assertEquals(bad, LookupFailure.BAD_RESPONSE, failureOf { provider.details(bad, 0L) })
        }
        assertEquals(1, fetcher.requested.size)
    }

    @Test
    fun `the real fetcher only talks to its own host over https`() {
        val fetcher = UrlConnectionFetcher("www.fueleconomy.gov")
        for (url in listOf(
            "http://www.fueleconomy.gov/ws/rest/x", "https://evil.example/ws/rest/x",
            "https://www.fueleconomy.gov.evil.example/x", "file:///etc/passwd",
        )) {
            try {
                fetcher.get(url)
                fail("should refuse $url")
            } catch (e: IllegalArgumentException) {
                // refused before any connection was made
            }
        }
        assertEquals(LookupFailure.BAD_RESPONSE, failureOf { fetcher.get("not a url") })
    }

    // ---- local storage of reference data and calibration

    @Test
    fun `reference data survives storage unchanged`() {
        val data = FuelEconomyGovParser.vehicle(vehicleJson, 99L)
        assertEquals(data, VehicleJson.decodeReference(VehicleJson.encode(data)))
        val partial = data.copy(cityLPer100Km = null, year = null)
        assertEquals(partial, VehicleJson.decodeReference(VehicleJson.encode(partial)))
        assertNull(VehicleJson.encode(null as com.avgspeed.companion.domain.ReferenceData?))
    }

    @Test
    fun `damaged reference text decodes to nothing`() {
        for (bad in listOf(null, "", " ", "{", "[]", "{}", """{"provider":"x"}""")) {
            assertNull(bad, VehicleJson.decodeReference(bad))
        }
        // Valid structure but no consumption at all is useless and is dropped.
        val empty = """{"provider":"p","id":"1","label":"l","make":"a","model":"b","fuel":"","trans":"","fetched":1}"""
        assertNull(VehicleJson.decodeReference(empty))
    }

    @Test
    fun `calibration history survives storage and tolerates damage`() {
        val entries = listOf(
            CalibrationEntry(1, 1000L, 500.0, 45.5, 8.5),
            CalibrationEntry(2, 2000L, 612.3, 51.25, null),
        )
        assertEquals(entries, VehicleJson.decodeEntries(VehicleJson.encode(entries)))
        assertNull(VehicleJson.encode(emptyList<CalibrationEntry>()))
        assertEquals(emptyList<CalibrationEntry>(), VehicleJson.decodeEntries(null))
        assertEquals(emptyList<CalibrationEntry>(), VehicleJson.decodeEntries("garbage"))
        assertEquals(emptyList<CalibrationEntry>(), VehicleJson.decodeEntries("{\"a\":1}"))
        // One broken element does not lose the good ones.
        val mixed = """[{"id":1,"date":5,"km":500,"l":40},{"id":2,"km":"x"},{"km":1,"l":1},7]"""
        assertEquals(listOf(1L), VehicleJson.decodeEntries(mixed).map { it.id })
    }
}
