package me.lovearound.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.lovearound.android.AppModel
import me.lovearound.android.tr

/** Firebase refuses more than a few emails in a row: one a minute from here. */
private const val RESEND_AFTER_MS = 60_000L

/**
 * «Проверь почту»: an account made with an email and a password confirms its
 * address by the link in Firebase's email. Right after making it and from
 * «Аккаунт», with «Позже»; when the server answers 403 email_not_verified (or
 * with AppModel.APP_REQUIRES_VERIFY), without it: the app waits for the link.
 * Coming back to the app checks by itself (AppModel.becameActive).
 */
@Composable
fun VerifyScreen(model: AppModel) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var noteIsProblem by remember { mutableStateOf(true) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val needed = model.verify == AppModel.Verify.Needed
    val left = (model.verifySentAt + RESEND_AFTER_MS - now).coerceAtLeast(0)
    // The countdown on «Отправить ещё раз».
    LaunchedEffect(model.verifySentAt) {
        while (true) {
            now = System.currentTimeMillis()
            if (model.verifySentAt + RESEND_AFTER_MS <= now) break
            delay(1000)
        }
    }
    if (!needed) androidx.activity.compose.BackHandler { model.laterVerify() }

    Column(Modifier
        .fillMaxSize()
        .background(C.paper)
        .systemBarsPadding()
        .verticalScroll(rememberScrollState())
        .padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(72.dp))
        Box(Modifier.size(88.dp).clip(CircleShape).background(C.heartSoft), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Email, null, tint = C.heart, modifier = Modifier.size(40.dp))
        }
        Text(tr("Проверь почту"), color = C.ink, fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 22.dp))
        val text = if (!model.verifyMade) tr("Осталось подтвердить почту: нажми ссылку в письме, которое пришло на {email}.", "email" to "\u0000")
        else tr("Отправили письмо на {email}. Нажми ссылку в нём, чтобы подтвердить, что почта твоя.", "email" to "\u0000")
        val (before, after) = text.split("\u0000").let { it[0] to it.getOrElse(1) { "" } }
        Text(buildAnnotatedString {
            append(before)
            withStyle(SpanStyle(color = C.ink, fontWeight = FontWeight.SemiBold)) { append(model.email ?: "") }
            append(after)
        }, color = C.muted, fontSize = 17.sp, textAlign = TextAlign.Center, lineHeight = 23.sp,
            modifier = Modifier.padding(top = 10.dp, start = 8.dp, end = 8.dp).widthIn(max = 480.dp))
        Spacer(Modifier.height(36.dp))
        Column(Modifier.widthIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WideButton(if (checking) tr("Проверяем…") else tr("Я подтвердил(а)"), {
                checking = true
                note = null
                scope.launch {
                    val said = model.checkVerified()
                    checking = false
                    note = said
                    noteIsProblem = true
                }
            }, enabled = !checking)
            WideButton(
                if (left > 0) tr("Отправить ещё раз через {time}", "time" to "0:%02d".format((left + 999) / 1000)) else tr("Отправить ещё раз"),
                {
                    note = null
                    scope.launch {
                        val problem = model.sendVerification()
                        note = problem ?: tr("Отправили ещё раз")
                        noteIsProblem = problem != null
                    }
                }, filled = false, enabled = left == 0L)
            note?.let {
                Text(it, color = if (noteIsProblem) C.danger else C.muted, fontSize = 15.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth())
            }
            Text(tr("Письма нет? Загляни в «Спам»."), color = C.faint, fontSize = 14.sp, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        }
        Spacer(Modifier.weight(1f))
        // Alone, without «Позже», the way out is in the middle like the rest.
        Row(Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(top = 28.dp, bottom = 8.dp),
            horizontalArrangement = if (needed) Arrangement.Center else Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            TextLink(tr("Не та почта? Выйти"), C.muted) { scope.launch { model.signOutHere() } }
            if (!needed) TextLink(tr("Позже"), C.link) { model.laterVerify() }
        }
    }
}

@Composable
private fun TextLink(text: String, color: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    Text(text, color = color, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 4.dp, vertical = 12.dp))
}
