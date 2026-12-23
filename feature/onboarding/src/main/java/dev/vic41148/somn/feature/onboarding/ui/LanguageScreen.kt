package dev.vic41148.somn.feature.onboarding.ui

import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Nightlight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dev.vic41148.somn.core.data.repository.SomnPreferencesRepository
import dev.vic41148.somn.core.domain.model.TimeFormatPreference
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import dev.vic41148.somn.feature.onboarding.R

/**
 * Very first onboarding screen: pick the app language before any personal questions.
 * The choice applies immediately through AppCompat and is auto-stored for later launches,
 * so backing out of onboarding still leaves the user in the language they tapped.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LanguageScreen(onNext: () -> Unit) {
    val currentLanguage = LocalConfiguration.current.locales[0]?.language
    var selected by rememberSaveable {
        mutableStateOf(when (currentLanguage) {
            "ru" -> "ru"
            "ko" -> "ko"
            else -> "en"
        })
    }

    fun apply(tag: String) {
        selected = tag
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
    }

    val context = LocalContext.current
    val preferencesRepository = remember {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            TimeFormatEntryPoint::class.java
        ).preferencesRepository()
    }
    val timeFormat by preferencesRepository.timeFormatPreference.collectAsState(
        initial = TimeFormatPreference.SYSTEM
    )
    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Default.Nightlight,
            contentDescription = null,
            modifier = Modifier.size(80.dp),
            tint = MaterialTheme.colorScheme.primary
        )

        Spacer(modifier = Modifier.height(24.dp))

        Text(
            text = "Somn",
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = stringResource(R.string.language_title),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(32.dp))

        LanguageOption(
            label = stringResource(R.string.language_english),
            selected = selected == "en",
            onClick = { apply("en") }
        )
        Spacer(modifier = Modifier.height(12.dp))
        LanguageOption(
            label = stringResource(R.string.language_russian),
            selected = selected == "ru",
            onClick = { apply("ru") }
        )
        Spacer(modifier = Modifier.height(12.dp))
        LanguageOption(
            label = stringResource(R.string.language_korean),
            selected = selected == "ko",
            onClick = { apply("ko") }
        )

        Spacer(modifier = Modifier.height(24.dp))

        Text(
            text = stringResource(R.string.time_format_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(8.dp))
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            TimeFormatPreference.entries.forEachIndexed { index, pref ->
                SegmentedButton(
                    selected = timeFormat == pref,
                    onClick = {
                        scope.launch { preferencesRepository.updateTimeFormatPreference(pref) }
                    },
                    shape = SegmentedButtonDefaults.itemShape(
                        index = index,
                        count = TimeFormatPreference.entries.size
                    ),
                    label = {
                        Text(
                            stringResource(
                                when (pref) {
                                    TimeFormatPreference.SYSTEM -> R.string.time_format_system
                                    TimeFormatPreference.TWELVE_HOUR -> R.string.time_format_12h
                                    TimeFormatPreference.TWENTY_FOUR_HOUR -> R.string.time_format_24h
                                }
                            )
                        )
                    }
                )
            }
        }

        Spacer(modifier = Modifier.height(32.dp))

        Button(
            onClick = onNext,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary
            )
        ) {
            Text(
                text = stringResource(R.string.continue_action),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun LanguageOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    if (selected) {
        Button(
            onClick = onClick,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary
            )
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
    } else {
        OutlinedButton(
            onClick = onClick,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium
            )
        }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface TimeFormatEntryPoint {
    fun preferencesRepository(): SomnPreferencesRepository
}
