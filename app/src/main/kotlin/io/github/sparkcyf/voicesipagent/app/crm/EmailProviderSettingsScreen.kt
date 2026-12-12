package io.github.sparkcyf.voicesipagent.app.crm

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun EmailProviderSettingsScreen(modifier: Modifier = Modifier, onBack: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val store = remember { SecureEmailSettings(context) }
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf(store.load()) }
    var status by remember { mutableStateOf("") }

    fun saveGmailAuthorization(accessToken: String) {
        scope.launch {
            status = "جارٍ التحقق من حساب Google…"
            runCatching {
                val email = GmailAuthorization.fetchAuthorizedEmail(accessToken)
                val updated = settings.copy(
                    gmailAccountEmail = email,
                    senderEmail = settings.senderEmail.ifBlank { email },
                    gmailAuthorized = true,
                )
                withContext(Dispatchers.IO) { store.save(updated) }
                updated
            }.onSuccess { updated ->
                settings = updated
                status = "تم ربط ${updated.gmailAccountEmail}. لم تُرسل أي رسالة."
            }.onFailure { error ->
                status = "تعذر ربط Gmail: ${error.message ?: "تعذر التحقق من الحساب"}"
            }
        }
    }

    val gmailAuthorizationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val intent = result.data
        if (result.resultCode != Activity.RESULT_OK || intent == null) {
            status = "لم يكتمل تفويض Google. لم تُرسل أي رسالة."
        } else {
            runCatching { GmailAuthorization.accessTokenFromResult(context, intent) }
                .onSuccess(::saveGmailAuthorization)
                .onFailure { status = "تعذر إكمال تفويض Google: ${it.message ?: "خطأ غير معروف"}" }
        }
    }

    fun connectGmail() {
        val activity = context as? Activity
        if (activity == null) {
            status = "تعذر فتح تفويض Google من هذه الشاشة."
            return
        }
        status = "جارٍ طلب صلاحية الإرسال المحدودة من Google…"
        Identity.getAuthorizationClient(activity).authorize(GmailAuthorization.createRequest())
            .addOnSuccessListener { result ->
                if (result.hasResolution()) {
                    val pendingIntent = result.pendingIntent
                    if (pendingIntent == null) {
                        status = "تطلب Google موافقة إضافية لكن لم تُرجع شاشة التفويض. أعد المحاولة."
                    } else {
                        gmailAuthorizationLauncher.launch(
                            IntentSenderRequest.Builder(pendingIntent.intentSender).build(),
                        )
                    }
                } else {
                    val token = result.accessToken.orEmpty()
                    if (token.isBlank()) status = "لم تُرجع Google رمز وصول صالحًا. أعد الربط."
                    else saveGmailAuthorization(token)
                }
            }
            .addOnFailureListener { error ->
                status = "فشل طلب تفويض Gmail: ${error.message ?: "تحقق من إعداد Android OAuth في Google Cloud."}"
            }
    }

    fun testConnection() {
        val validation = validationMessage(settings)
        if (validation != null) {
            status = validation
            return
        }
        scope.launch {
            status = "جارٍ اختبار الاتصال… لن يتم إرسال رسالة."
            runCatching {
                withContext(Dispatchers.IO) { store.save(settings) }
                when (settings.provider) {
                    EmailProviderKind.SMTP -> SmtpEmailDeliveryProvider(settings).testConnection()
                    EmailProviderKind.GMAIL_API -> {
                        val token = GmailAuthorization.acquireAccessToken(context)
                        val email = GmailAuthorization.fetchAuthorizedEmail(token)
                        require(email.equals(settings.gmailAccountEmail, ignoreCase = true)) {
                            "حساب Google المفوض ($email) لا يطابق الحساب المحفوظ (${settings.gmailAccountEmail}). أعد ربط الحساب الصحيح."
                        }
                    }
                }
            }.onSuccess {
                status = if (settings.provider == EmailProviderKind.SMTP) {
                    "نجح الاتصال والمصادقة مع SMTP. لم تُرسل أي رسالة."
                } else {
                    "نجح تفويض Gmail والتحقق من الحساب. لم تُرسل أي رسالة."
                }
            }.onFailure { error ->
                status = "فشل اختبار الاتصال: ${error.message ?: "خطأ غير معروف"}"
            }
        }
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("إعداد مزود البريد", style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onBack) { Text("رجوع") }
        }
        Text("الإرسال لا يبدأ إلا من أمر بدء/جدولة الحملة. بيانات SMTP مشفرة محليًا بـ Android Keystore؛ ولا تُحفظ رموز OAuth أو بيانات العملاء في إعدادات المزود.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { settings = settings.copy(provider = EmailProviderKind.SMTP) }) {
                Text(if (settings.provider == EmailProviderKind.SMTP) "✓ SMTP" else "SMTP")
            }
            OutlinedButton(onClick = { settings = settings.copy(provider = EmailProviderKind.GMAIL_API) }) {
                Text(if (settings.provider == EmailProviderKind.GMAIL_API) "✓ Gmail API" else "Gmail API")
            }
        }

        if (settings.provider == EmailProviderKind.SMTP) {
            Text("إعداد اتصال SMTP", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(settings.smtpHost, { settings = settings.copy(smtpHost = it) }, Modifier.fillMaxWidth(), label = { Text("خادم SMTP") }, placeholder = { Text("smtp.example.com") }, singleLine = true)
            OutlinedTextField(settings.smtpPort, { settings = settings.copy(smtpPort = it.filter(Char::isDigit)) }, Modifier.fillMaxWidth(), label = { Text("المنفذ") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
            OutlinedTextField(settings.smtpUsername, { settings = settings.copy(smtpUsername = it) }, Modifier.fillMaxWidth(), label = { Text("اسم المستخدم") }, singleLine = true)
            OutlinedTextField(settings.smtpPassword, { settings = settings.copy(smtpPassword = it) }, Modifier.fillMaxWidth(), label = { Text("كلمة المرور / App password") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
            Text("أمن الاتصال", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmtpSecurity.entries.forEach { option ->
                    OutlinedButton(onClick = { settings = settings.copy(smtpSecurity = option) }) {
                        Text(if (settings.smtpSecurity == option) "✓ ${option.label()}" else option.label())
                    }
                }
            }
        } else {
            Text("ربط Gmail API", style = MaterialTheme.typography.titleMedium)
            Text(
                "أنشئ Android OAuth Client في Google Cloud للمُعرّف io.github.sparkcyf.voicesipagent وبصمة SHA-1 لشهادة توقيع التطبيق، وفعّل Gmail API وشاشة الموافقة. يطلب التطبيق gmail.send وبريد الحساب فقط؛ لا يُخزّن رمز الوصول.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(settings.gmailAccountEmail.ifBlank { "لم يُربط حساب Gmail بعد" }, style = MaterialTheme.typography.bodyMedium)
            Text(if (settings.gmailAuthorized) "حالة التفويض: تم الربط" else "حالة التفويض: غير مربوط", style = MaterialTheme.typography.bodySmall)
            Button(onClick = ::connectGmail) { Text(if (settings.gmailAuthorized) "إعادة ربط حساب Google" else "ربط حساب Google") }
        }

        Text("بيانات المُرسل", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(settings.senderName, { settings = settings.copy(senderName = it) }, Modifier.fillMaxWidth(), label = { Text("اسم المُرسل") }, singleLine = true)
        OutlinedTextField(settings.senderEmail, { settings = settings.copy(senderEmail = it) }, Modifier.fillMaxWidth(), label = { Text("عنوان البريد المُرسل") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), singleLine = true)
        if (settings.provider == EmailProviderKind.GMAIL_API) {
            Text("يجب أن يطابق عنوان المُرسل الحساب المفوّض في Gmail؛ لا يمكن استخدام عنوان غير مضاف كاسم مستعار موثّق.", style = MaterialTheme.typography.bodySmall)
        }

        Text("إعداد Gemini لتوليد المسودات", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(settings.geminiApiKey, { settings = settings.copy(geminiApiKey = it) }, Modifier.fillMaxWidth(), label = { Text("Gemini API Key") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
        TextButton(onClick = { runCatching { uriHandler.openUri("https://aistudio.google.com/api-keys") } }) {
            Text("الحصول على Gemini API Key من Google AI Studio")
        }
        OutlinedTextField(settings.geminiModel, { settings = settings.copy(geminiModel = it) }, Modifier.fillMaxWidth(), label = { Text("Model ID") }, placeholder = { Text("gemini-flash-latest") }, singleLine = true)
        OutlinedTextField(settings.geminiInstructions, { settings = settings.copy(geminiInstructions = it) }, Modifier.fillMaxWidth(), label = { Text("تعليمات كتابة الرسالة") }, minLines = 3)
        Text("عند طلب التوليد، تُرسل إلى Google بيانات الاسم والوظيفة والشركة وتعليمات الكتابة؛ لا يُرسل عنوان البريد أو الملاحظات. المفتاح مشفر على الجهاز، لكنه لا يُعد محميًا بالكامل داخل تطبيق عميل؛ استخدم خادمًا وسيطًا قبل التوزيع العام.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                status = runCatching {
                    store.save(settings)
                    "تم حفظ الإعدادات محليًا. لم يتم إرسال أي رسالة."
                }.getOrElse { "تعذر حفظ الإعدادات المشفرة: ${it.message ?: "خطأ غير معروف"}" }
            }) { Text("حفظ الإعدادات") }
            OutlinedButton(onClick = ::testConnection) { Text("اختبار الاتصال") }
            TextButton(onClick = { status = validationMessage(settings) ?: "الحقول الأساسية مكتملة؛ لم يتم إرسال أي رسالة." }) { Text("فحص الحقول") }
        }
        if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodyMedium, color = if (status.startsWith("فشل") || status.startsWith("تعذر")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        Text("اختبار الاتصال يتحقق من تسجيل الدخول/الصلاحية فقط ولا يرسل بريدًا. قد يحتاج Google إلى مراجعة OAuth قبل السماح بحسابات خارج وضع الاختبار.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
    }
}

private fun SmtpSecurity.label(): String = when (this) {
    SmtpSecurity.NONE -> "بدون TLS"
    SmtpSecurity.STARTTLS -> "STARTTLS"
    SmtpSecurity.TLS -> "TLS ضمني"
}

private fun validationMessage(settings: EmailProviderSettings): String? {
    if (settings.senderName.any { it == '\\r' || it == '\\n' }) return "اسم المُرسل لا يجوز أن يحتوي على أسطر جديدة."
    return when (settings.provider) {
        EmailProviderKind.SMTP -> when {
            !isValidEmail(settings.senderEmail) -> "تحقق من عنوان بريد المُرسل."
            settings.smtpHost.isBlank() -> "أدخل خادم SMTP."
            settings.smtpPort.toIntOrNull()?.let { it in 1..65535 } != true -> "أدخل منفذ SMTP صالحًا من 1 إلى 65535."
            (settings.smtpUsername.isBlank()) != (settings.smtpPassword.isBlank()) -> "أدخل اسم المستخدم وكلمة المرور معًا، أو اتركهما فارغين إذا كان الخادم لا يتطلب مصادقة."
            else -> null
        }
        EmailProviderKind.GMAIL_API -> when {
            !settings.gmailAuthorized || !isValidEmail(settings.gmailAccountEmail) -> "اربط حساب Google أولًا."
            settings.senderEmail.isNotBlank() && !settings.senderEmail.equals(settings.gmailAccountEmail, ignoreCase = true) -> "يجب أن يطابق بريد المُرسل حساب Gmail المفوّض."
            else -> null
        }
    }
}
