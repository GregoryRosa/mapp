package br.com.mapp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SupportAgent
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.mapp.core.support.ScreenNames
import br.com.mapp.core.support.SupportRules
import br.com.mapp.support.SupportRepository
import kotlinx.coroutines.flow.flowOf

/**
 * O que o botão de suporte faz na tela atual (guarda a tela de origem e abre o chat). Dado em
 * `MainActivity` por cima do NavHost; **null = tela sem o botão** (as próprias telas de suporte e a
 * portaria de assinatura).
 */
val LocalSupportAction = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * Botão de suporte **na barra do topo** (tarefa 17, 08/12/2026 — antes era um botão flutuante no meio da
 * borda direita, por cima do conteúdo). Entra sozinho no `BackTopBar` de toda tela e no cabeçalho da
 * tela inicial. Leva para o chat com o suporte e para o report de bug; a bolinha mostra quando o
 * suporte respondeu.
 */
@Composable
fun SupportTopButton() {
    val onOpen = LocalSupportAction.current ?: return
    val ctx = LocalContext.current
    val signedIn by SupportRepository.signedIn.collectAsStateWithLifecycle()
    val tickets by remember(signedIn) {
        if (signedIn) SupportRepository.myTickets(ctx) else flowOf(emptyList())
    }.collectAsStateWithLifecycle(emptyList())
    val unread = SupportRules.unreadForUser(tickets)

    IconButton(onClick = onOpen) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                Icons.Outlined.SupportAgent,
                contentDescription = if (unread > 0) "Suporte: $unread resposta nova" else "Suporte e report de bug",
                tint = MappColors.Teal,
                modifier = Modifier.size(24.dp),
            )
            if (unread > 0) {
                Box(
                    Modifier
                        .size(16.dp)
                        .offset(x = 11.dp, y = (-10).dp)
                        .clip(CircleShape)
                        .background(MappColors.Loss),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (unread > 9) "9+" else unread.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF2B0006),
                    )
                }
            }
        }
    }
}

/**
 * De onde o motorista abriu o suporte. A tela é guardada **no toque do botão** (não quando o
 * chamado é enviado), porque o botão leva para a tela de suporte e aí a "tela atual" já é outra.
 * As telas com abas avisam a aba aberta por [SupportTab].
 */
object SupportOrigin {
    private val tabs = mutableMapOf<String, String>()

    /** Tela em que o botão foi tocado, já com nome em português ("Financeiro → Relatórios"). */
    @Volatile var screen: String = ""
        private set

    fun setTab(route: String, tab: String) {
        synchronized(tabs) { tabs[route] = tab }
    }

    /** Chamado no toque do botão de suporte. */
    fun capture(route: String?) {
        val tab = route?.let { synchronized(tabs) { tabs[it] } }
        screen = ScreenNames.of(route, tab)
    }
}

/** Tela com abas: registra a aba aberta, para o chamado dizer "Financeiro → Relatórios". */
@Composable
fun SupportTab(route: String, tab: String) {
    LaunchedEffect(route, tab) { SupportOrigin.setTab(route, tab) }
}
