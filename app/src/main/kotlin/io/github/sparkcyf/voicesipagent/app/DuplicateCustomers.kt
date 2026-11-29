package io.github.sparkcyf.voicesipagent.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class DuplicateReason(val label: String) {
    PHONE("نفس رقم الهاتف"), EMAIL("نفس البريد الإلكتروني"), NAME_COMPANY("نفس الاسم والشركة"),
}

internal data class DuplicateMember(val id: String, val name: String, val maskedPhone: String, val company: String)
internal data class DuplicateGroup(val reason: DuplicateReason, val members: List<DuplicateMember>)

/**
 * Finds likely duplicate customers. Detection only: nothing is merged or deleted, because a merge
 * can lose notes, memories and consent history and must be decided by a person per record.
 */
internal object DuplicateCustomerDetector {
    private fun phoneKey(raw: String): String {
        if (raw.isBlank()) return ""
        return runCatching { PhoneNumberNormalizer.normalizeYemen(raw) }.getOrElse { raw.filter(Char::isDigit) }
    }

    private fun nameKey(value: String) = value.trim().lowercase().replace(Regex("\\s+"), " ")

    fun find(customers: List<VoicxCustomer>): List<DuplicateGroup> {
        val withId = customers.filter { !it.id.isNullOrBlank() }
        val groups = mutableListOf<DuplicateGroup>()
        fun collect(reason: DuplicateReason, keys: (VoicxCustomer) -> List<String>) {
            val buckets = linkedMapOf<String, MutableList<VoicxCustomer>>()
            withId.forEach { c -> keys(c).filter { it.isNotBlank() }.distinct().forEach { buckets.getOrPut(it) { mutableListOf() }.add(c) } }
            buckets.values.filter { it.map { c -> c.id }.distinct().size > 1 }.forEach { list ->
                groups += DuplicateGroup(reason, list.distinctBy { it.id }.map {
                    DuplicateMember(it.id.orEmpty(), it.name, ConsentCenterModel.maskPhone(it.phone), it.company)
                })
            }
        }
        collect(DuplicateReason.PHONE) { listOf(phoneKey(it.phone)) }
        collect(DuplicateReason.EMAIL) { listOf(it.personalEmail.trim().lowercase(), it.workEmail.trim().lowercase()) }
        collect(DuplicateReason.NAME_COMPANY) { c ->
            if (c.name.isBlank() || c.company.isBlank()) emptyList() else listOf(nameKey(c.name) + "|" + nameKey(c.company))
        }
        // The same set of customers flagged for several reasons is shown once, with the strongest reason.
        return groups.distinctBy { g -> g.members.map { it.id }.sorted() }
    }
}

@Composable
internal fun DuplicateCustomersPage(rt: GatewayRuntime, onOpenCustomer: (String) -> Unit) {
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var groups by remember { mutableStateOf<List<DuplicateGroup>?>(null) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(rt, refresh) {
        loading = true
        val result = withContext(Dispatchers.IO) { runCatching { DuplicateCustomerDetector.find(rt.allCustomers()) } }
        groups = result.getOrNull()
        error = result.exceptionOrNull()?.let { "تعذر فحص العملاء: ${it.javaClass.simpleName}" }.orEmpty()
        loading = false
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("العملاء المحتمل تكرارهم", style = MaterialTheme.typography.headlineSmall)
            OutlinedButton(onClick = { refresh++ }) { Text("إعادة الفحص") }
        }
        Text(
            "للكشف فقط. لا يُدمج أو يُحذف أي عميل تلقائياً حفاظاً على الملاحظات والذاكرة وسجل الموافقات؛ افتح كل سجل وراجعه يدوياً.",
            style = MaterialTheme.typography.bodySmall,
        )
        when {
            loading -> CircularProgressIndicator()
            error.isNotBlank() -> Text(error, color = MaterialTheme.colorScheme.error)
            groups.isNullOrEmpty() -> Text("لا توجد بيانات مكررة.")
            else -> groups.orEmpty().forEach { g ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(g.reason.label, style = MaterialTheme.typography.titleSmall)
                        g.members.forEach { m ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("${m.name.ifBlank { "بدون اسم" }} | ${m.maskedPhone}${if (m.company.isNotBlank()) " | ${m.company}" else ""}",
                                    style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { onOpenCustomer(m.id) }) { Text("فتح") }
                            }
                        }
                    }
                }
            }
        }
    }
}
