package dev.afina.modules.experiment_audit

import dev.afina.core.integrations.BuiltinModule
import dev.afina.core.integrations.ModuleFactory
import dev.afina.core.integrations.ModuleHost
import dev.afina.core.integrations.ModuleManifest
import dev.afina.core.integrations.ToolCallContext
import dev.afina.core.integrations.ToolCallResult
import dev.afina.core.integrations.ToolManifest
import dev.afina.core.integrations.stringArg
import dev.afina.core.model.PermissionDecision
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class OutcomeAuditStats(
    val total: Int,
    val confirmed: Int,
    val falsified: Int,
    val insufficient: Int,
    val executionFailure: Int,
    val unknown: Int,
) {
    fun text(): String = if (total == 0) "Нет данных опытов: сравнивать нечего."
    else "Опытов: $total; подтверждено $confirmed, опровергнуто $falsified, недостаточно данных $insufficient, сбой выполнения $executionFailure, неизвестно $unknown."
}

object OutcomeAudit {
    fun summarize(outcomes: String): OutcomeAuditStats {
        var confirmed = 0
        var falsified = 0
        var insufficient = 0
        var failure = 0
        var unknown = 0
        for (raw in outcomes.split(',', ';', '\n').map { it.trim().lowercase() }.filter { it.isNotBlank() }) {
            when (raw) {
                "success", "подтверждено" -> confirmed++
                "falsified", "опровергнуто" -> falsified++
                "insufficient_data", "недостаточно_данных" -> insufficient++
                "execution_failure", "сбой" -> failure++
                else -> unknown++
            }
        }
        return OutcomeAuditStats(confirmed + falsified + insufficient + failure + unknown,
            confirmed, falsified, insufficient, failure, unknown)
    }
}

/** Pure access policy so refusal cases are testable without a host. */
object AccessPolicy {
    fun denyReason(userId: String?, cloudTarget: Boolean): String? = when {
        userId == null -> "user_required"
        cloudTarget -> "local_only"
        else -> null
    }
}

class EntryPoint : ModuleFactory {
    override fun create(host: ModuleHost, manifest: ModuleManifest): BuiltinModule = AuditModule(manifest)
}

private class AuditModule(override val manifest: ModuleManifest) : BuiltinModule {
    override suspend fun authorize(context: ToolCallContext, tool: ToolManifest): PermissionDecision? {
        AccessPolicy.denyReason(context.userId, context.cloudTarget)?.let { return PermissionDecision(false, reason = it) }
        return null
    }

    override suspend fun execute(context: ToolCallContext, tool: ToolManifest): ToolCallResult {
        if (tool.name != "experiment_audit_summary") return ToolCallResult.failure("unknown_tool", "Неизвестный инструмент.")
        val stats = OutcomeAudit.summarize(context.args.stringArg("outcomes").orEmpty())
        return ToolCallResult(true, stats.text(), buildJsonObject {
            put("total", stats.total); put("confirmed", stats.confirmed); put("falsified", stats.falsified)
            put("insufficient", stats.insufficient); put("executionFailure", stats.executionFailure)
            put("unknown", stats.unknown)
        })
    }
}
