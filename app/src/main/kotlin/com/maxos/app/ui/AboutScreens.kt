package com.maxos.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maxos.app.R

@Composable
fun AboutScreen(onOpenLegal: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        ScreenHeader("About", onBack)
        Column(Modifier.fillMaxWidth().padding(top = 96.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
            Lockup()
            Text("Max OS $version", style = TextStyle(fontFamily = JetBrainsMono, fontSize = 12.sp, color = MaxColors.textTertiary))
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = onOpenLegal) { Text("Privacy & legal") }
        }
    }
}

/** What leaves the phone and who processes it. Also the first thing a new user sees. */
@Composable
fun Disclosure() {
    Section("Your privacy") {
        Text(stringResource(R.string.disclosure_provider), style = MaterialTheme.typography.titleMedium)
        listOf(R.string.disclosure_when, R.string.disclosure_screen, R.string.disclosure_key).forEach {
            Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = MaxColors.textSecondary)
        }
    }
}

@Composable
fun LegalScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val licenses = remember {
        runCatching { context.assets.list("licenses").orEmpty().map { f -> context.assets.open("licenses/$f").bufferedReader().use { it.readText() } } }.getOrDefault(emptyList())
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(16.dp)) {
        ScreenHeader("Privacy & legal", onBack)
        Disclosure()
        Section("Fonts") {
            Text(stringResource(R.string.legal_fonts), style = MaterialTheme.typography.bodyMedium, color = MaxColors.textSecondary)
            licenses.forEach { Text(it.trim(), style = MaterialTheme.typography.bodySmall, color = MaxColors.textTertiary) }
        }
    }
}

@Preview
@Composable
private fun AboutPreview() = MaxTheme { AboutScreen({}, {}) }
