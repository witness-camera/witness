package com.witnessrecord.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.witnessrecord.app.R
import com.witnessrecord.app.service.CaseLibrary
import com.witnessrecord.app.service.Prefs
import com.witnessrecord.app.service.Transcriber
import com.witnessrecord.app.ui.theme.SecondaryLabel
import com.witnessrecord.app.ui.theme.Surface
import com.witnessrecord.app.ui.theme.WitnessRed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

private const val LANGUAGE_KEY = "transcriptLanguage"

/**
 * Choose a language and transcribe one item's audio, on the phone. The iOS
 * build's `TranscribeSheet`.
 */
@Composable
fun TranscribeDialog(itemID: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val unavailable = remember { Transcriber.unavailableReason(context) }

    var languages by remember { mutableStateOf<List<Transcriber.Language>?>(null) }
    var chosen by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Double?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(Unit) {
        if (unavailable != null) return@LaunchedEffect
        val found = Transcriber.languages(context)
        languages = found
        val saved = Prefs.getString(LANGUAGE_KEY) ?: Locale.getDefault().toLanguageTag()
        chosen = Transcriber.bestMatch(saved, found)?.tag
    }

    fun run() {
        val item = CaseLibrary.item(itemID) ?: return
        val audio = CaseLibrary.audioFile(item) ?: return
        val language = chosen ?: return
        val installed = languages.orEmpty().firstOrNull { it.tag == language }?.installed ?: true
        Prefs.setString(LANGUAGE_KEY, language)
        error = null
        progress = 0.0
        job = scope.launch {
            try {
                if (!installed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Transcriber.requestDownload(context, language)
                    error = context.getString(R.string.transcribe_language_missing)
                    progress = null
                    return@launch
                }
                val transcript = Transcriber.transcribe(context, audio, language) { progress = it }
                CaseLibrary.setTranscript(itemID, transcript)
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.transcribe_failed, 0)
                progress = null
            }
        }
    }

    // The recogniser needs the microphone permission even to read a file.
    val askMicrophone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) run() else error = context.getString(R.string.transcribe_permission)
    }
    fun start() {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) run() else askMicrophone.launch(Manifest.permission.RECORD_AUDIO)
    }

    val working = progress != null
    val selected = languages.orEmpty().firstOrNull { it.tag == chosen }

    AlertDialog(
        onDismissRequest = { if (!working) onDismiss() },
        containerColor = Surface,
        title = { Text(stringResource(R.string.transcribe_title), color = Color.White) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when {
                    unavailable != null -> Text(unavailable, color = SecondaryLabel, fontSize = 14.sp)
                    languages == null -> Text(stringResource(R.string.transcribe_checking), color = SecondaryLabel, fontSize = 14.sp)
                    languages.orEmpty().isEmpty() ->
                        Text(stringResource(R.string.transcribe_no_languages), color = SecondaryLabel, fontSize = 14.sp)
                    else -> {
                        Box {
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable(enabled = !working) { menuOpen = true }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(stringResource(R.string.transcribe_language), color = Color.White, fontSize = 16.sp, modifier = Modifier.weight(1f))
                                Text(selected?.name.orEmpty(), color = WitnessRed, fontSize = 16.sp)
                            }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                languages.orEmpty().forEach { language ->
                                    DropdownMenuItem(
                                        text = { Text(language.name) },
                                        onClick = { chosen = language.tag; menuOpen = false },
                                    )
                                }
                            }
                        }
                        Text(
                            stringResource(
                                if (selected?.installed == false) R.string.transcribe_download_note
                                else R.string.transcribe_on_device_note
                            ),
                            color = SecondaryLabel, fontSize = 13.sp,
                        )
                    }
                }
                progress?.let {
                    LinearProgressIndicator(progress = { it.toFloat() }, color = WitnessRed, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.transcribe_progress, (it * 100).toInt()), color = Color.White, fontSize = 14.sp)
                    Text(stringResource(R.string.transcribe_keep_open), color = SecondaryLabel, fontSize = 12.sp)
                }
                error?.let { Text(it, color = WitnessRed, fontSize = 14.sp) }
            }
        },
        confirmButton = {
            TextButton(enabled = !working && selected != null && unavailable == null, onClick = { start() }) {
                Text(stringResource(R.string.transcribe_start), color = if (!working && selected != null) WitnessRed else SecondaryLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = { job?.cancel(); onDismiss() }) {
                Text(stringResource(R.string.action_cancel), color = SecondaryLabel)
            }
        },
    )
}
