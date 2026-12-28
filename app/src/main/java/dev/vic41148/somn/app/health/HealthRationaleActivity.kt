package dev.vic41148.somn.app.health

import androidx.compose.ui.res.stringResource
import dev.vic41148.somn.app.R
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.vic41148.somn.core.ui.theme.SomnTheme

/**
 * Health Connect permission rationale, shown from inside Health Connect's own permission
 * screen (pre-Android-14 `ACTION_SHOW_PERMISSIONS_RATIONALE`). On 14+ the
 * `HealthConnectRationaleAlias` covers the framework path, this covers Health Connect as
 * a separate app. Reads the same story as the in-app toggle: optional, on-device, pausable.
 */
class HealthRationaleActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            SomnTheme {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .verticalScroll(rememberScrollState())
                        .padding(24.dp)
                ) {
                    Text(
                        text = stringResource(R.string.health_rationale_title),
                        style = MaterialTheme.typography.headlineSmall
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.health_rationale_details),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    Button(onClick = { finish() }) {
                        Text(stringResource(R.string.health_done))
                    }
                }
            }
        }
    }
}
