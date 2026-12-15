package com.avgspeed.companion.data

import com.avgspeed.companion.domain.ReferenceData
import com.avgspeed.companion.domain.Units
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/*
 * External vehicle data (M Edition 1.2). The ONLY place in the app that uses the network, and only
 * when the user presses "Look up" or "Refresh" in the vehicle screen. The GPS measurement loop never
 * touches it.
 */

enum class LookupFailure { OFFLINE, TIMEOUT, HTTP_ERROR, BAD_RESPONSE, NOT_FOUND, UNSUPPORTED }

class LookupException(val failure: LookupFailure, message: String? = null, cause: Throwable? = null) :
    Exception(message ?: failure.name, cause)

/** Fetches one URL as text. Replaced in tests; throws [LookupException] on any failure. */
fun interface HttpFetcher {
    fun get(url: String): String
}

/** Plain HTTPS GET with short timeouts, a size limit, no redirects and no cookies. */
class UrlConnectionFetcher(
    private val allowedHost: String,
    private val timeoutMillis: Int = 8_000,
    private val maxBytes: Int = 1_000_000,
) : HttpFetcher {
    override fun get(url: String): String {
        val parsed = try { URL(url) } catch (e: java.net.MalformedURLException) {
            throw LookupException(LookupFailure.BAD_RESPONSE, "bad url", e)
        }
        // Only the documented host, only over HTTPS: a stray URL can never send the request elsewhere.
        require(parsed.protocol == "https" && parsed.host == allowedHost) { "host not allowed" }
        val connection = parsed.openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = timeoutMillis
            connection.readTimeout = timeoutMillis
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "application/json")
            // A generic client name only; no device or personal data.
            connection.setRequestProperty("User-Agent", "WazeAverageSpeedM/1.2")
            val status = connection.responseCode
            when {
                status == HttpURLConnection.HTTP_OK -> Unit
                status == HttpURLConnection.HTTP_NOT_FOUND -> throw LookupException(LookupFailure.NOT_FOUND, "HTTP 404")
                else -> throw LookupException(LookupFailure.HTTP_ERROR, "HTTP $status")
            }
            return connection.inputStream.use { stream ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    if (out.size() + n > maxBytes) throw LookupException(LookupFailure.BAD_RESPONSE, "too large")
                    out.write(buffer, 0, n)
                }
                out.toString(Charsets.UTF_8.name())
            }
        } catch (e: LookupException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw LookupException(LookupFailure.TIMEOUT, "timeout", e)
        } catch (e: IOException) {
            throw LookupException(LookupFailure.OFFLINE, "network", e)
        } finally {
            connection.disconnect()
        }
    }
}

data class VehicleVariant(val id: String, val text: String)

/** A source of reference consumption data. Add another implementation to support another database. */
interface ReferenceProvider {
    val id: String
    val displayName: String

    /** Variants matching what the user typed; empty list when there is no match. */
    fun variants(year: Int, make: String, model: String): List<VehicleVariant>

    fun details(variantId: String, nowMillis: Long): ReferenceData
}

/**
 * U.S. EPA / DOE FuelEconomy.gov web services (https://www.fueleconomy.gov/feg/ws/). Free, no key,
 * JSON. Mostly vehicles sold in the United States, so many European and older models are missing,
 * and the figures are US test-cycle values (adjusted by the EPA), not measurements of your car.
 */
class FuelEconomyGovProvider(
    private val fetcher: HttpFetcher = UrlConnectionFetcher(HOST),
    private val baseUrl: String = "https://$HOST/ws/rest",
) : ReferenceProvider {
    override val id = ID
    override val displayName = "FuelEconomy.gov (US EPA)"

    override fun variants(year: Int, make: String, model: String): List<VehicleVariant> {
        val wanted = model.trim()
        if (wanted.isEmpty() || make.isBlank()) throw LookupException(LookupFailure.NOT_FOUND, "no make or model")
        val models = FuelEconomyGovParser.menu(
            fetcher.get("$baseUrl/vehicle/menu/model?year=$year&make=${enc(make.trim())}"),
        ).map { it.text }
        val matching = models.filter { it.equals(wanted, ignoreCase = true) }
            .ifEmpty { models.filter { it.contains(wanted, ignoreCase = true) } }
            .take(MAX_MODELS)
        if (matching.isEmpty()) throw LookupException(LookupFailure.NOT_FOUND, "no model")
        val variants = ArrayList<VehicleVariant>()
        for (name in matching) {
            val options = FuelEconomyGovParser.menu(
                fetcher.get("$baseUrl/vehicle/menu/options?year=$year&make=${enc(make.trim())}&model=${enc(name)}"),
            )
            options.mapTo(variants) { VehicleVariant(it.value, "$name: ${it.text}") }
            if (variants.size >= MAX_VARIANTS) break
        }
        if (variants.isEmpty()) throw LookupException(LookupFailure.NOT_FOUND, "no variants")
        return variants.take(MAX_VARIANTS)
    }

    override fun details(variantId: String, nowMillis: Long): ReferenceData {
        if (variantId.isEmpty() || !variantId.all { it.isDigit() }) {
            throw LookupException(LookupFailure.BAD_RESPONSE, "bad id")
        }
        return FuelEconomyGovParser.vehicle(fetcher.get("$baseUrl/vehicle/$variantId"), nowMillis)
    }

    private fun enc(text: String) = URLEncoder.encode(text, "UTF-8")

    companion object {
        const val ID = "fueleconomy.gov"
        const val HOST = "www.fueleconomy.gov"
        private const val MAX_MODELS = 3
        private const val MAX_VARIANTS = 20
    }
}

/**
 * Reads the FuelEconomy.gov JSON. Written against the documented structure (menu items with
 * "text" and "value"; vehicle records with comb08, city08, highway08 in US MPG). Tolerant of a
 * single item arriving as an object instead of an array, and of numbers arriving as strings.
 */
object FuelEconomyGovParser {
    data class MenuItem(val text: String, val value: String)

    fun menu(json: String): List<MenuItem> {
        val root = parseObject(json)
        val items = root.opt("menuItem") ?: return emptyList()
        val array = when (items) {
            is JSONArray -> items
            is JSONObject -> JSONArray().put(items)
            else -> return emptyList()
        }
        val out = ArrayList<MenuItem>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val text = item.optString("text", "").trim()
            val value = item.optString("value", "").trim()
            if (text.isNotEmpty() && value.isNotEmpty()) out.add(MenuItem(text, value))
        }
        return out
    }

    fun vehicle(json: String, nowMillis: Long): ReferenceData {
        val v = parseObject(json)
        val atv = v.optString("atvType", "")
        val fuel1 = v.optString("fuelType1", v.optString("fuelType", ""))
        // Electric and plug-in vehicles are reported in MPGe or mixed fuels: no litres to compare.
        if (atv.equals("EV", ignoreCase = true) || fuel1.contains("Electric", ignoreCase = true) ||
            atv.contains("Plug-in", ignoreCase = true)
        ) {
            throw LookupException(LookupFailure.UNSUPPORTED, "electric or plug-in")
        }
        val combined = Units.mpgToLPer100Km(number(v, "comb08"))
        val city = Units.mpgToLPer100Km(number(v, "city08"))
        val highway = Units.mpgToLPer100Km(number(v, "highway08"))
        if (combined == null && city == null && highway == null) {
            throw LookupException(LookupFailure.BAD_RESPONSE, "no consumption fields")
        }
        val id = v.optString("id", "").trim()
        val make = v.optString("make", "").trim()
        val model = v.optString("model", "").trim()
        if (id.isEmpty() || make.isEmpty() || model.isEmpty()) {
            throw LookupException(LookupFailure.BAD_RESPONSE, "missing identity")
        }
        val engine = listOf(
            v.optString("cylinders", "").takeIf { it.isNotBlank() && it != "null" }?.let { "$it cyl" },
            v.optString("displ", "").takeIf { it.isNotBlank() && it != "null" }?.let { "$it L" },
        ).filterNotNull().joinToString(" ")
        val trany = v.optString("trany", "")
        return ReferenceData(
            provider = FuelEconomyGovProvider.ID,
            vehicleId = id,
            label = listOf(v.optString("year", "").trim(), make, model, engine, trany)
                .filter { it.isNotEmpty() }.joinToString(" "),
            year = v.optString("year", "").trim().toIntOrNull(),
            make = make,
            model = model,
            combinedLPer100Km = combined,
            cityLPer100Km = city,
            highwayLPer100Km = highway,
            fuelType = fuel1,
            transmission = trany,
            fetchedAtMillis = nowMillis,
        )
    }

    private fun number(o: JSONObject, key: String): Double = o.optString(key, "").trim().toDoubleOrNull() ?: Double.NaN

    private fun parseObject(json: String): JSONObject = try {
        JSONObject(json)
    } catch (e: JSONException) {
        throw LookupException(LookupFailure.BAD_RESPONSE, "not json", e)
    }
}
