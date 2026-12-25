package vip.mystery0.pixel.telo.ui.activity

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import vip.mystery0.pixel.telo.data.diagnostics.DiagnosticLogStore
import vip.mystery0.pixel.telo.MainActivity
import vip.mystery0.pixel.telo.R
import vip.mystery0.pixel.telo.data.diagnostics.CrashRecord
import vip.mystery0.pixel.telo.data.diagnostics.DiagnosticRepository
import vip.mystery0.pixel.telo.data.remote.OfficialDiagnosticApi
import vip.mystery0.pixel.telo.ui.screen.DiagnosticReportScreen
import vip.mystery0.pixel.telo.ui.theme.PixelTeloTheme
import vip.mystery0.pixel.telo.viewmodel.DiagnosticReportViewModel

/** 独立进程只初始化报告页所需依赖，不访问主进程的 Koin。 */
class ErrorReportActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val record = runCatching {
            val raw = intent.getStringExtra("record") ?: return@runCatching null
            DiagnosticLogStore.json.decodeFromString<CrashRecord>(raw)
        }.getOrNull() ?: return finish()

        val report by viewModels<DiagnosticReportViewModel> {
            viewModelFactory {
                initializer {
                    val api = OfficialDiagnosticApi.retrofit(OfficialDiagnosticApi.client())
                        .create(OfficialDiagnosticApi::class.java)
                    DiagnosticReportViewModel(
                        DiagnosticRepository(applicationContext, api), record, intent.getStringExtra("stack"),
                    )
                }
            }
        }
        setContent {
            PixelTeloTheme {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        DiagnosticReportScreen(report) {
                            Button(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    startActivity(Intent(this@ErrorReportActivity, MainActivity::class.java)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                                    finish()
                                },
                            ) { Text(stringResource(R.string.diag_restart)) }
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { finishAndRemoveTask() },
                            ) { Text(stringResource(R.string.diag_close)) }
                        }
                    }
                }
            }
        }
    }
}
