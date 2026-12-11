package org.froonn.all_in_one.feature.remote.server

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.post
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.froonn.all_in_one.core.bridge.BridgeRouteContributor
import org.froonn.all_in_one.feature.remote.ringer.PhoneFinderRinger

/**
 * Contributes authenticated `/api/ring` endpoints to trigger or stop the loud "Find My Phone"
 * alarm on Galaxy S24 from any paired desktop companion.
 */
class RemoteRouteContributor(
    private val ringer: PhoneFinderRinger,
) : BridgeRouteContributor {

    override fun registerAuthenticatedRoutes(route: Route) {
        route.post("/api/ring") {
            val action = call.request.queryParameters["action"]?.lowercase()
            if (action == "stop") {
                ringer.stopRinging()
                val json = buildJsonObject {
                    put("ok", true)
                    put("ringing", false)
                }.toString()
                call.respondText(json, ContentType.Application.Json, HttpStatusCode.OK)
                return@post
            }

            val duration = call.request.queryParameters["duration"]?.toIntOrNull()
                ?.coerceIn(PhoneFinderRinger.MIN_DURATION_SEC, PhoneFinderRinger.MAX_DURATION_SEC)
                ?: PhoneFinderRinger.DEFAULT_DURATION_SEC

            val started = ringer.startRinging(duration)
            val json = buildJsonObject {
                put("ok", started)
                put("ringing", ringer.isRinging.value)
                put("duration_sec", duration)
            }.toString()
            call.respondText(json, ContentType.Application.Json, HttpStatusCode.OK)
        }

        route.delete("/api/ring") {
            ringer.stopRinging()
            val json = buildJsonObject {
                put("ok", true)
                put("ringing", false)
            }.toString()
            call.respondText(json, ContentType.Application.Json, HttpStatusCode.OK)
        }
    }
}
