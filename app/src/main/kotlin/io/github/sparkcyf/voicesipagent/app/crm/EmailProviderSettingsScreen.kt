package io.github.sparkcyf.voicesipagent.app.crm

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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp

@Composable
fun EmailProviderSettingsScreen(modifier: Modifier = Modifier, onBack: () -> Unit) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val store = remember { SecureEmailSettings(context) }
    var settings by remember { mutableStateOf(store.load()) }
    var status by remember { mutableStateOf("") }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("إعداد مزود البريد", style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onBack) { Text("رجوع") }
        }
        Text("اختر مزود الإرسال. كلمة مرور SMTP تُشفّر باستخدام Android Keystore، ولا تُحفظ في Room.", style = MaterialTheme.typography.bodySmall)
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
            OutlinedTextField(settings.gmailClientId, { settings = settings.copy(gmailClientId = it) }, Modifier.fillMaxWidth(), label = { Text("Google OAuth Client ID") }, singleLine = true)
            OutlinedTextField(settings.gmailAccountEmail, { settings = settings.copy(gmailAccountEmail = it) }, Modifier.fillMaxWidth(), label = { Text("حساب Gmail المُرسل") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), singleLine = true)
            Text(
                "يتطلب Gmail API موافقة OAuth من صاحب الحساب وصلاحية gmail.send. هذه الشاشة تحفظ إعداد Client ID فقط؛ تسجيل الدخول وتفويض Google سيُضافان مع تكامل API. لا تدخل كلمة مرور حساب Google هنا.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        Text("بيانات المُرسل", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(settings.senderName, { settings = settings.copy(senderName = it) }, Modifier.fillMaxWidth(), label = { Text("اسم المُرسل") }, singleLine = true)
        OutlinedTextField(settings.senderEmail, { settings = settings.copy(senderEmail = it) }, Modifier.fillMaxWidth(), label = { Text("عنوان البريد المُرسل") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), singleLine = true)

        Text("إعداد Gemini لتوليد المسودات", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            settings.geminiApiKey,
            { settings = settings.copy(geminiApiKey = it) },
            Modifier.fillMaxWidth(),
            label = { Text("Gemini API Key") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
        )
        TextButton(onClick = { runCatching { uriHandler.openUri("https://aistudio.google.com/api-keys") } }) {
            Text("الحصول على Gemini API Key من Google AI Studio")
        }
        OutlinedTextField(
            settings.geminiModel,
            { settings = settings.copy(geminiModel = it) },
            Modifier.fillMaxWidth(),
            label = { Text("Model ID") },
            placeholder = { Text("gemini-flash-latest") },
            singleLine = true,
        )
        OutlinedTextField(
            settings.geminiInstructions,
            { settings = settings.copy(geminiInstructions = it) },
            Modifier.fillMaxWidth(),
            label = { Text("تعليمات كتابة الرسالة") },
            minLines = 3,
        )
        Text("عند طلب التوليد، تُرسل إلى Google بيانات الاسم والوظيفة والشركة وتعليمات الكتابة؛ لا يُرسل عنوان البريد أو الملاحظات. المفتاح مشفر على الجهاز، لكنه لا يُعد محميًا بالكامل داخل تطبيق عميل؛ استخدم خادمًا وسيطًا قبل التوزيع العام.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                status = runCatching {
                    store.save(settings)
                    "تم حفظ إعدادات المزود على هذا الجهاز. لم يتم إرسال أي رسالة."
                }.getOrElse { "تعذر حفظ الإعدادات المشفرة: ${it.message ?: "خطأ غير معروف"}" }
            }) { Text("حفظ الإعدادات") }
            OutlinedButton(onClick = {
                status = validationMessage(settings)
            }) { Text("فحص اكتمال الحقول") }
        }
        if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodyMedium)
        Text("ملاحظة: فحص الإعدادات لا يختبر اتصال الخادم ولا يرسل رسالة. سيصبح الاختبار الفعلي متاحًا بعد ربط طبقة الإرسال.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
    }
}

private fun SmtpSecurity.label(): String = when (this) {
    SmtpSecurity.NONE -> "بدون TLS"
    SmtpSecurity.STARTTLS -> "STARTTLS"
    SmtpSecurity.TLS -> "TLS ضمني"
}

private fun validationMessage(settings: EmailProviderSettings): String {
    if (!isValidEmail(settings.senderEmail)) return "تحقق من عنوان بريد المُرسل."
    return when (settings.provider) {
        EmailProviderKind.SMTP -> when {
            settings.smtpHost.isBlank() -> "أدخل خادم SMTP."
            settings.smtpPort.toIntOrNull()?.let { it in 1..65535 } != true -> "أدخل منفذ SMTP صالحًا من 1 إلى 65535."
            settings.smtpUsername.isBlank() || settings.smtpPassword.isBlank() -> "أدخل اسم المستخدم وكلمة المرور أو App Password."
            else -> "الحقول الأساسية مكتملة. لم يتم اختبار الاتصال أو إرسال رسالة."
        }
        EmailProviderKind.GMAIL_API -> when {
            settings.gmailClientId.isBlank() -> "أدخل Google OAuth Client ID."
            !isValidEmail(settings.gmailAccountEmail) -> "أدخل حساب Gmail صالحًا."
            else -> "إعداد Client ID مكتمل. يلزم إكمال OAuth وتفويض الحساب قبل الإرسال."
        }
    }
}
