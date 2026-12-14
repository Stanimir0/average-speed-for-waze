package com.avgspeed.companion.location

import com.avgspeed.companion.domain.LocationSample

interface LocationSource {
    fun start(onSamples: (List<LocationSample>) -> Unit, onError: (Throwable) -> Unit)
    fun stop()
}
