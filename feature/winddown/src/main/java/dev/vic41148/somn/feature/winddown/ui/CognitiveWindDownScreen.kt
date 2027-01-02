package dev.vic41148.somn.feature.winddown.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.feature.winddown.R

internal data class CognitiveDumpState(val text: String = "") {
    fun update(next: String): CognitiveDumpState = copy(text = next)
    fun clear(): CognitiveDumpState = CognitiveDumpState("")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CognitiveWindDownScreen(
    onBack: () -> Unit = {}
) {
    var text by rememberSaveable { mutableStateOf("") }
    val dumpState = CognitiveDumpState(text)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.cognitive_dump)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(24.dp),
            horizontalAlignment = Alignment.Start
        ) {
            Text(
                text = stringResource(R.string.cognitive_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(24.dp))

            OutlinedTextField(
                value = dumpState.text,
                onValueChange = { text = dumpState.update(it).text },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                placeholder = { Text(stringResource(R.string.cognitive_placeholder)) },
                textStyle = MaterialTheme.typography.bodyLarge
            )

            Spacer(modifier = Modifier.height(24.dp))

            Button(
                onClick = { text = dumpState.clear().text }, // Deliberately clear it to "let go"
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.let_it_go))
            }
        }
    }
}
