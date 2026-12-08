package br.com.mapp.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.CardGiftcard
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.LocalTaxi
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Receipt
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified

/**
 * **Ícones no lugar de emojis** nas telas do app (tarefa 18, 08/12/2026): o texto continua escrito com o
 * emoji na frente ("⚠️ Falta…", "🧾 Contas do mês…") e o [IconText] troca esse emoji por um ícone do
 * Material na mesma cor do resto do app. Emoji que não está na lista fica como texto. Notificação, Card e
 * ícone "M" (fora do Compose) continuam com emoji.
 */
private class Lead(val icon: ImageVector, val tint: Color? = null)

private val LEADS: List<Pair<String, Lead>> = listOf(
    "⚠️" to Lead(Icons.Outlined.WarningAmber, MappColors.Warn),
    "⚠" to Lead(Icons.Outlined.WarningAmber, MappColors.Warn),
    "✅" to Lead(Icons.Outlined.CheckCircle, MappColors.Green),
    "✓" to Lead(Icons.Outlined.Check, MappColors.Green),
    "🎯" to Lead(Icons.Outlined.Flag),
    "🚕" to Lead(Icons.Outlined.LocalTaxi),
    "📍" to Lead(Icons.Outlined.Place),
    "📲" to Lead(Icons.Outlined.PhoneAndroid),
    "🧭" to Lead(Icons.Outlined.Explore),
    "🧾" to Lead(Icons.Outlined.Receipt),
    "💡" to Lead(Icons.Outlined.Lightbulb),
    "🛡️" to Lead(Icons.Outlined.Shield),
    "🛡" to Lead(Icons.Outlined.Shield),
    "📊" to Lead(Icons.Outlined.BarChart),
    "🎁" to Lead(Icons.Outlined.CardGiftcard),
    "🐞" to Lead(Icons.Outlined.BugReport),
    "💬" to Lead(Icons.Outlined.ChatBubbleOutline),
    "✎" to Lead(Icons.Outlined.Edit),
    "▶" to Lead(Icons.Outlined.PlayArrow),
    "↺" to Lead(Icons.Outlined.Restore),
    "⏸" to Lead(Icons.Outlined.Pause),
)

/** Ícone do emoji no começo de [text] e o texto sem ele; sem emoji conhecido = (null, texto). */
private fun splitLead(text: String): Pair<Lead?, String> {
    val hit = LEADS.firstOrNull { text.startsWith(it.first) } ?: return null to text
    return hit.second to text.removePrefix(hit.first).trimStart()
}

/**
 * Igual a um [Text], mas com o emoji do começo trocado por ícone. Ícone na cor dele (aviso âmbar,
 * confirmação verde) ou na do texto.
 */
@Composable
fun IconText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    maxLines: Int = Int.MAX_VALUE,
) {
    val (lead, rest) = splitLead(text)
    if (lead == null) {
        Text(text, modifier, style = style, color = color, fontWeight = fontWeight, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
        return
    }
    val textColor = if (color.isSpecified) color else LocalContentColor.current
    val iconSize = with(LocalDensity.current) {
        val fs = style.fontSize
        if (fs.isSpecified) (fs.toDp() * 1.25f) else 18.dp
    }
    Row(modifier, verticalAlignment = Alignment.Top) {
        Icon(
            lead.icon,
            contentDescription = null,
            tint = lead.tint ?: textColor,
            modifier = Modifier.padding(top = 1.dp).size(iconSize),
        )
        Spacer(Modifier.width(6.dp))
        Text(rest, style = style, color = color, fontWeight = fontWeight, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}
