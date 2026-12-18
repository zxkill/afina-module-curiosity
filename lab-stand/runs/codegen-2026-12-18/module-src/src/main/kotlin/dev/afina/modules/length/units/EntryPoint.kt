package dev.afina.modules.length_units

import dev.afina.core.integrations.*
import dev.afina.core.integrations.stringArg
import dev.afina.core.model.PermissionDecision
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.round

object LengthUnits {
    private val factors = mapOf("mm" to 0.001, "cm" to 0.01, "m" to 1.0, "km" to 1000.0, "in" to 0.0254)

    fun accessReason(userId: String?, cloud: Boolean): String? {
        if (userId == null) return "user_required"
        if (cloud) return "local_only"
        return null
    }

    fun convert(valueText: String?, from: String?, to: String?): Result<Double> {
        val f = from?.trim()?.lowercase()
        val t = to?.trim()?.lowercase()
        if (f == null || t == null || f !in factors || t !in factors) {
            return Result.failure(IllegalArgumentException("invalid_unit"))
        }
        val v = valueText?.trim()?.toDoubleOrNull()
        if (v == null || !v.isFinite()) return Result.failure(IllegalArgumentException("invalid_value"))
        val raw = v * factors.getValue(f) / factors.getValue(t)
        val rounded = round(raw * 1_000_000.0) / 1_000_000.0
        return Result.success(rounded)
    }
}

class EntryPoint : ModuleFactory {
    override fun create(host: ModuleHost, manifest: ModuleManifest): BuiltinModule = object : BuiltinModule {
        override val manifest = manifest

        override suspend fun authorize(context: ToolCallContext, tool: ToolManifest): PermissionDecision? {
            val reason = LengthUnits.accessReason(context.userId, context.cloudTarget)
            return reason?.let { PermissionDecision(false, reason = it) }
        }

        override suspend fun execute(context: ToolCallContext, tool: ToolManifest): ToolCallResult {
            val value = context.args.stringArg("value")
            val from = context.args.stringArg("from")
            val to = context.args.stringArg("to")
            if (value.isNullOrBlank() || from.isNullOrBlank() || to.isNullOrBlank()) {
                return ToolCallResult.failure("invalid_args", "Не указаны value, from и to")
            }
            val result = LengthUnits.convert(value, from, to)
            val out = result.getOrElse { err ->
                val code = err.message ?: "invalid_args"
                val text = if (code == "invalid_unit") "Неизвестная единица: используйте mm, cm, m, km, in" else "Некорректное значение value"
                return ToolCallResult.failure(code, text)
            }
            return ToolCallResult(true, "$value $from = $out $to", data = buildJsonObject {
                put("value", out)
                put("from", from.trim().lowercase())
                put("to", to.trim().lowercase())
            })
        }
    }
}