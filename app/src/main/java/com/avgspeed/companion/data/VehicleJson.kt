package com.avgspeed.companion.data

import com.avgspeed.companion.domain.CalibrationEntry
import com.avgspeed.companion.domain.ReferenceData
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Local storage format of the cached reference data and the calibration history. Damaged text decodes to nothing. */
object VehicleJson {
    fun encode(r: ReferenceData?): String? = r?.let {
        JSONObject()
            .put("provider", it.provider)
            .put("id", it.vehicleId)
            .put("label", it.label)
            .put("year", it.year ?: JSONObject.NULL)
            .put("make", it.make)
            .put("model", it.model)
            .put("combined", it.combinedLPer100Km ?: JSONObject.NULL)
            .put("city", it.cityLPer100Km ?: JSONObject.NULL)
            .put("highway", it.highwayLPer100Km ?: JSONObject.NULL)
            .put("fuel", it.fuelType)
            .put("trans", it.transmission)
            .put("fetched", it.fetchedAtMillis)
            .toString()
    }

    fun decodeReference(text: String?): ReferenceData? {
        if (text.isNullOrBlank()) return null
        return try {
            val o = JSONObject(text)
            fun d(key: String) = if (o.isNull(key)) null else o.optDouble(key).takeIf { it.isFinite() && it > 0.0 }
            val data = ReferenceData(
                provider = o.getString("provider"),
                vehicleId = o.getString("id"),
                label = o.optString("label", ""),
                year = if (o.isNull("year")) null else o.optInt("year"),
                make = o.optString("make", ""),
                model = o.optString("model", ""),
                combinedLPer100Km = d("combined"),
                cityLPer100Km = d("city"),
                highwayLPer100Km = d("highway"),
                fuelType = o.optString("fuel", ""),
                transmission = o.optString("trans", ""),
                fetchedAtMillis = o.getLong("fetched"),
            )
            data.takeIf { it.combinedLPer100Km != null || it.cityLPer100Km != null || it.highwayLPer100Km != null }
        } catch (e: JSONException) {
            null
        }
    }

    fun encode(entries: List<CalibrationEntry>): String? {
        if (entries.isEmpty()) return null
        val array = JSONArray()
        for (e in entries) {
            array.put(
                JSONObject()
                    .put("id", e.id)
                    .put("date", e.dateMillis)
                    .put("km", e.distanceKm)
                    .put("l", e.liters)
                    .put("base", e.baselineAtEntry ?: JSONObject.NULL),
            )
        }
        return array.toString()
    }

    fun decodeEntries(text: String?): List<CalibrationEntry> {
        if (text.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(text)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val km = o.optDouble("km")
                val l = o.optDouble("l")
                if (!km.isFinite() || !l.isFinite() || !o.has("id")) return@mapNotNull null
                CalibrationEntry(
                    id = o.getLong("id"),
                    dateMillis = o.optLong("date"),
                    distanceKm = km,
                    liters = l,
                    baselineAtEntry = if (o.isNull("base")) null else o.optDouble("base").takeIf { it.isFinite() },
                )
            }
        } catch (e: JSONException) {
            emptyList()
        }
    }
}
