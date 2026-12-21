package com.maxos.app.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.maxos.app.R

val CardShape = RoundedCornerShape(18.dp)
val Hairline = BorderStroke(1.dp, MaxColors.hairline)

@Composable
fun ScreenHeader(title: String, onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), "Back") }
        Text(title, Modifier.padding(start = 4.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
    }
}

/** A titled group of rows. */
@Composable
fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(CardShape).background(MaxColors.surface).border(Hairline, CardShape).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(title.uppercase(), Modifier.semantics { heading() }, style = MaterialTheme.typography.labelSmall, color = MaxColors.textTertiary)
        content()
    }
}

/** A row that opens something. */
@Composable
fun LinkRow(title: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp),
        Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaxColors.textSecondary)
        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(20.dp), tint = MaxColors.textTertiary)
    }
}

@Composable
fun SwitchRow(title: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = on, onCheckedChange = onChange, modifier = Modifier.semantics { contentDescription = title })
    }
}

@Composable
fun Note(text: String, modifier: Modifier = Modifier, color: Color = MaxColors.textSecondary) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = color)
}

/** Icon over a label, for the bar at the bottom of Home. */
@Composable
fun BarButton(@DrawableRes icon: Int, label: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val tint = if (on) MaxColors.ember else MaxColors.textSecondary
    Column(
        modifier.clip(CardShape).clickable(role = Role.Button, onClick = onClick).padding(vertical = 10.dp),
        Arrangement.spacedBy(4.dp),
        Alignment.CenterHorizontally
    ) {
        Icon(painterResource(icon), null, Modifier.size(24.dp), tint = tint)
        Text(label, style = MaterialTheme.typography.labelMedium, color = tint)
    }
}
