package me.rerere.rikkahub.data.hermes

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.provider.providers.hermes.HermesGateway
import java.io.IOException

internal data class HermesCronJob(
    val id: String,
    val name: String,
    val schedule: String,
    val nextRunAt: String?,
    val enabled: Boolean,
    val state: String?,
)

internal class HermesCronJobs(private val gateway: HermesGateway.Cron) {
    suspend fun list(): List<HermesCronJob> {
        val result = gateway.manage("list") { put("include_disabled", true) }
        val jobs = result["jobs"] as? JsonArray ?: throw IOException("Hermes cron response is missing jobs")
        return jobs.map { row ->
            val job = row as? JsonObject ?: throw IOException("Invalid Hermes cron job")
            HermesCronJob(
                id = job.requiredString("job_id"),
                name = job.requiredString("name"),
                schedule = job.requiredString("schedule"),
                nextRunAt = job.text("next_run_at")?.takeIf { it.isNotBlank() },
                enabled = (job["enabled"] as? JsonPrimitive)?.booleanOrNull
                    ?: throw IOException("Hermes cron job is missing enabled"),
                state = job.text("state"),
            )
        }
    }

    suspend fun add(name: String, schedule: String, prompt: String) {
        gateway.manage("add") {
            put("name", name)
            put("schedule", schedule)
            put("prompt", prompt)
        }
    }

    suspend fun setEnabled(id: String, enabled: Boolean) {
        gateway.manage(if (enabled) "resume" else "pause") { put("name", id) }
    }

    suspend fun remove(id: String) {
        gateway.manage("remove") { put("name", id) }
    }

    private fun JsonObject.text(key: String): String? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun JsonObject.requiredString(key: String): String =
        text(key) ?: throw IOException("Hermes cron job is missing $key")
}
