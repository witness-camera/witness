package com.witnessrecord.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.Cloud
import kotlinx.coroutines.launch
import com.witnessrecord.app.billing.ProEntitlement
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.input.KeyboardType
import com.witnessrecord.app.R
import com.witnessrecord.app.live.LiveQueue
import com.witnessrecord.app.live.RealtimeSettings
import com.witnessrecord.app.live.RealtimeStatus
import com.witnessrecord.app.live.SavedStream
import com.witnessrecord.app.live.SavedStreams
import com.witnessrecord.app.model.EmergencyContact
import com.witnessrecord.app.ui.theme.SecondaryLabel
import com.witnessrecord.app.ui.theme.Surface
import com.witnessrecord.app.ui.theme.WitnessGreen
import com.witnessrecord.app.ui.theme.WitnessOrange
import com.witnessrecord.app.ui.theme.WitnessRed
import kotlin.math.ceil
import kotlin.math.roundToInt

// Witness Realtime screens (the iOS build's RealtimeViews.swift and LiveStreamsView.swift).
//
// Every entry point here hides itself while `RealtimeSettings.isAvailable` is
// false, i.e. until a relay address is built in, so this code ships before the
// service launches without anything appearing to people.

private val Yellow = Color(0xFFFFD60A)

/** Whole minutes of the free allowance left, rounded up: any second left still streams. */
private fun freeMinutesLeft(seconds: Double): Int = ceil(seconds / 60.0).toInt()

// ------------------------------------------------------------------ the LIVE mark

/**
 * Realtime's own mark: a red LIVE tag. [off] is still clearly red and readable
 * (an outlined tag rather than a greyed one), so it invites a tap instead of
 * looking disabled.
 */
@Composable
fun LiveMark(large: Boolean = false, off: Boolean = false) {
    val tint = if (off) WitnessRed else Color.White
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (large) 7.dp else 5.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (off) WitnessRed.copy(alpha = 0.14f) else WitnessRed)
            .let { if (off) it.border(BorderStroke(1.5.dp, WitnessRed), RoundedCornerShape(6.dp)) else it }
            .padding(horizontal = if (large) 12.dp else 8.dp, vertical = if (large) 6.dp else 4.dp),
    ) {
        Box(Modifier.size(if (large) 9.dp else 6.dp).clip(CircleShape).background(tint))
        Text(
            text = "LIVE",
            color = tint,
            fontSize = if (large) 16.sp else 12.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.6.sp,
        )
    }
}

// ------------------------------------------------------------ the Home screen switch

/**
 * Turns Realtime on or off for the next recording, starting from the mode
 * setting. Free users see their remaining minutes; when none are left, a tap
 * opens the Realtime page instead.
 */
@Composable
fun RealtimeRecordSwitch(onOpenAbout: () -> Unit) {
    if (!RealtimeSettings.isAvailable) return
    val context = LocalContext.current
    val mode by RealtimeSettings.uploadModeFlow.collectAsState()
    val freeSeconds by RealtimeStatus.freeSecondsRemaining.collectAsState()
    val entitled by ProEntitlement.isRealtime.collectAsState()
    val freeLeft = freeMinutesLeft(freeSeconds)
    val on = mode.streams && (entitled || freeLeft > 0)

    var contactsVersion by remember { mutableStateOf(0) }
    val hasContacts = remember(contactsVersion) { RealtimeSettings.contactsForLink(context).isNotEmpty() }
    var showNoContacts by remember { mutableStateOf(false) }
    var showContactForm by remember { mutableStateOf(false) }

    fun setOn(value: Boolean) {
        val current = RealtimeSettings.uploadMode
        if (value && !current.streams) RealtimeSettings.uploadMode = RealtimeSettings.UploadMode.REALTIME_AND_CLOUD
        else if (!value && current.streams) RealtimeSettings.uploadMode = RealtimeSettings.UploadMode.CLOUD_ONLY
        RealtimeSettings.nextRecordingOverride = null
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Same size and style as Home's "Show viewfinder" toggle: the label on
        // the left, the LIVE tag where the switch sits.
        val stateLabel = stringResource(if (on) R.string.rt_streaming_live else R.string.rt_stream_live)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .widthIn(min = 205.dp)
                .heightIn(min = 51.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.08f))
                .clickable {
                    when {
                        !entitled && freeLeft <= 0 -> onOpenAbout()
                        // Turning it on with nobody to send the link to: say so first.
                        !on && !hasContacts -> showNoContacts = true
                        else -> setOn(!on)
                    }
                }
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .semantics { contentDescription = stateLabel },
        ) {
            Text(text = stateLabel, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Color.White, modifier = Modifier.padding(end = 12.dp))
            LiveMark(off = !on)
        }

        val caption = when {
            entitled -> stringResource(R.string.rt_about_title)
            freeLeft <= 0 -> stringResource(R.string.rt_caption_used)
            else -> stringResource(R.string.rt_caption_free_left, freeLeft)
        }
        Text(
            text = caption,
            fontSize = 12.sp,
            color = if (entitled) SecondaryLabel else WitnessRed,
            textAlign = TextAlign.Center,
            modifier = Modifier.let { if (entitled) it else it.clickable(onClick = onOpenAbout) },
        )

        // LIVE already on (from the mode setting) with nobody to send the link
        // to: keep it visible, not only in an alert.
        if (on && !hasContacts) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.clickable { showContactForm = true }.padding(horizontal = 16.dp),
            ) {
                Icon(Icons.Filled.Warning, contentDescription = null, tint = Yellow, modifier = Modifier.size(14.dp))
                Text(
                    text = stringResource(R.string.rt_no_contact_warning),
                    fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Yellow, textAlign = TextAlign.Center,
                )
            }
        }
    }

    if (showNoContacts) {
        AlertDialog(
            onDismissRequest = { showNoContacts = false },
            containerColor = Surface,
            title = { Text(stringResource(R.string.rt_no_contact_title), color = Color.White) },
            text = { Text(stringResource(R.string.rt_no_contact_message), color = SecondaryLabel) },
            confirmButton = {
                TextButton(onClick = { showNoContacts = false; showContactForm = true }) {
                    Text(stringResource(R.string.rt_add_contact_action), color = WitnessRed)
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { showNoContacts = false; setOn(true) }) {
                        Text(stringResource(R.string.rt_stream_anyway), color = WitnessRed)
                    }
                    TextButton(onClick = { showNoContacts = false }) {
                        Text(stringResource(R.string.action_cancel), color = SecondaryLabel)
                    }
                }
            },
        )
    }
    if (showContactForm) {
        EmergencyContactDialog(onDismiss = { showContactForm = false; contactsVersion++ })
    }
}

// ------------------------------------------------------------- while recording

/** A small status mark for the recording screen: live (with how the upload is doing), or stopped for want of minutes. */
@Composable
fun RealtimeRecordingBadge() {
    val live by RealtimeStatus.isLive.collectAsState()
    val quota by RealtimeStatus.stoppedForQuota.collectAsState()
    val health by RealtimeStatus.health.collectAsState()
    if (live) {
        val healthLabel = stringResource(
            when (health) {
                LiveQueue.Health.GOOD -> R.string.rt_health_good
                LiveQueue.Health.SLOW -> R.string.rt_health_slow
                LiveQueue.Health.BACKLOG -> R.string.rt_health_backlog
            }
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LiveMark()
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(
                        when (health) {
                            LiveQueue.Health.GOOD -> WitnessGreen
                            LiveQueue.Health.SLOW -> Yellow
                            LiveQueue.Health.BACKLOG -> WitnessRed
                        }
                    )
                    .semantics { contentDescription = healthLabel },
            )
        }
    } else if (quota) {
        Text(
            text = stringResource(R.string.rt_badge_quota),
            fontSize = 11.sp,
            color = Color.White.copy(alpha = 0.7f),
        )
    }
}

// -------------------------------------------------------------- emergency contact

/** A small form for adding one emergency contact, opened when nobody would get the link. */
@Composable
fun EmergencyContactDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    val trimmedEmail = email.trim()
    val valid = name.isNotBlank() && trimmedEmail.contains("@") &&
        !trimmedEmail.startsWith("@") && !trimmedEmail.endsWith("@")
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surface,
        title = { Text(stringResource(R.string.rt_contact_title), color = Color.White) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DarkTextField(name, { name = it }, stringResource(R.string.contact_name))
                DarkTextField(email, { email = it }, stringResource(R.string.contact_email), KeyboardType.Email)
                DarkTextField(phone, { phone = it }, stringResource(R.string.contact_phone), KeyboardType.Phone)
                Text(
                    text = stringResource(R.string.rt_contact_footer, stringResource(R.string.rt_inbox_tip)),
                    fontSize = 12.sp, color = SecondaryLabel,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = {
                    val contacts = EmergencyContact.load(context) +
                        EmergencyContact.newContact(name.trim(), trimmedEmail, phone.trim())
                    EmergencyContact.save(context, contacts)
                    onDismiss()
                },
            ) { Text(stringResource(R.string.contact_add), color = if (valid) WitnessRed else SecondaryLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel), color = SecondaryLabel) }
        },
    )
}

// ------------------------------------------------------------------- settings

/** The Realtime section of Settings. Nothing at all until Realtime is available. */
@Composable
internal fun RealtimeSettingsSection(onShowStreams: () -> Unit, onShowAbout: () -> Unit) {
    if (!RealtimeSettings.isAvailable) return
    val context = LocalContext.current
    val mode by RealtimeSettings.uploadModeFlow.collectAsState()
    val freeSeconds by RealtimeStatus.freeSecondsRemaining.collectAsState()
    val streams by SavedStreams.all.collectAsState()
    var autoSend by remember { mutableStateOf(RealtimeSettings.autoSendLinkToContacts) }
    var protectedOn by remember { mutableStateOf(RealtimeSettings.ProtectedMode.isOn) }
    val protectedLocked = RealtimeSettings.ProtectedMode.isLocked
    var contactsVersion by remember { mutableStateOf(0) }
    val hasContacts = remember(contactsVersion) { RealtimeSettings.contactsForLink(context).isNotEmpty() }
    var showContactForm by remember { mutableStateOf(false) }
    val subscribed by ProEntitlement.isRealtime.collectAsState()

    SettingsSection(
        header = stringResource(R.string.rt_settings_title),
        footer = stringResource(
            when (mode) {
                RealtimeSettings.UploadMode.CLOUD_ONLY -> R.string.rt_footer_cloud_only
                RealtimeSettings.UploadMode.REALTIME_AND_CLOUD -> R.string.rt_footer_both
                RealtimeSettings.UploadMode.REALTIME_ONLY -> R.string.rt_footer_only
            }
        ),
    ) {
        // First thing in the section: without a contact nobody gets the watch
        // link, so offer the form right here.
        if (!hasContacts) {
            Column(
                modifier = Modifier.fillMaxWidth().clickable { showContactForm = true }.padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(R.string.rt_add_contact_action), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                Text(stringResource(R.string.rt_settings_add_contact_body), fontSize = 13.sp, color = WitnessOrange)
            }
        }
        Text(
            text = stringResource(R.string.rt_mode_title),
            fontSize = 16.sp, color = Color.White,
            modifier = Modifier.padding(top = 10.dp),
        )
        ModeRow(R.string.rt_mode_cloud, mode == RealtimeSettings.UploadMode.CLOUD_ONLY) {
            RealtimeSettings.uploadMode = RealtimeSettings.UploadMode.CLOUD_ONLY
        }
        ModeRow(R.string.rt_mode_both, mode == RealtimeSettings.UploadMode.REALTIME_AND_CLOUD) {
            RealtimeSettings.uploadMode = RealtimeSettings.UploadMode.REALTIME_AND_CLOUD
        }
        ModeRow(R.string.rt_mode_only, mode == RealtimeSettings.UploadMode.REALTIME_ONLY) {
            RealtimeSettings.uploadMode = RealtimeSettings.UploadMode.REALTIME_ONLY
        }
        Row(
            modifier = Modifier.fillMaxWidth().clickable(onClick = onShowStreams).padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Filled.Sensors, contentDescription = null, tint = WitnessRed, modifier = Modifier.size(22.dp))
            Text(stringResource(R.string.rt_your_streams), fontSize = 16.sp, color = Color.White, modifier = Modifier.weight(1f))
            Text(streams.size.toString(), fontSize = 15.sp, color = SecondaryLabel)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = SecondaryLabel, modifier = Modifier.size(18.dp))
        }
        RtToggleRow(
            title = stringResource(R.string.rt_auto_send),
            checked = autoSend,
            onCheckedChange = { autoSend = it; RealtimeSettings.autoSendLinkToContacts = it },
        )
        RtToggleRow(
            title = stringResource(R.string.rt_protected_title),
            checked = protectedOn || protectedLocked,
            enabled = !protectedLocked,
            onCheckedChange = { protectedOn = it; RealtimeSettings.ProtectedMode.setOn(it) },
        )
        Text(
            text = stringResource(if (protectedLocked) R.string.rt_protected_locked else R.string.rt_protected_hint),
            fontSize = 12.sp, color = SecondaryLabel,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        if (!subscribed) {
            RtValueRow(
                stringResource(R.string.rt_free_minutes_label),
                stringResource(R.string.rt_free_minutes_value, (freeSeconds / 60).toInt()),
            )
        }
        TextRow(stringResource(R.string.rt_about_row), Color.White, onShowAbout)
    }
    if (showContactForm) {
        EmergencyContactDialog(onDismiss = { showContactForm = false; contactsVersion++ })
    }
}

@Composable
private fun ModeRow(label: Int, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = onSelect,
            colors = RadioButtonDefaults.colors(selectedColor = WitnessRed, unselectedColor = SecondaryLabel),
        )
        Text(stringResource(label), fontSize = 15.sp, color = Color.White)
    }
}

@Composable
private fun RtToggleRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title, fontSize = 16.sp,
            color = if (enabled) Color.White else SecondaryLabel,
            modifier = Modifier.weight(1f),
        )
        androidx.compose.material3.Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = WitnessRed),
        )
    }
}

@Composable
private fun RtValueRow(title: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text = title, fontSize = 16.sp, color = Color.White, modifier = Modifier.weight(1f))
        Text(text = value, fontSize = 15.sp, color = SecondaryLabel, maxLines = 1)
    }
}

// ------------------------------------------------------------- saved streams

/** Saved Realtime streams: the way back to a stream during its 30 days. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveStreamsScreen(onDismiss: () -> Unit) {
    BackHandler { onDismiss() }
    val streams by SavedStreams.all.collectAsState()
    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black, titleContentColor = Color.White),
                title = { Text(stringResource(R.string.rt_streams_title)) },
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.rt_close), tint = Color.White)
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        ) {
            if (streams.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = 80.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Filled.Sensors, contentDescription = null, tint = SecondaryLabel, modifier = Modifier.size(44.dp))
                    Text(stringResource(R.string.rt_streams_empty_title), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    Text(
                        stringResource(R.string.rt_streams_empty_body),
                        fontSize = 14.sp, color = SecondaryLabel, textAlign = TextAlign.Center,
                    )
                }
            } else {
                CaseSection(footer = stringResource(R.string.rt_streams_footer)) {
                    streams.forEach { LiveStreamRow(it) }
                }
            }
        }
    }
}

/** One saved stream: when, days left, Watch and Share. */
@Composable
fun LiveStreamRow(stream: SavedStream) {
    val context = LocalContext.current
    val live by RealtimeStatus.isLive.collectAsState()
    val viewer by RealtimeStatus.viewerUrl.collectAsState()
    val isNow = live && viewer == stream.link
    val days = stream.daysLeft()
    val whenText = remember(stream.startedAt) {
        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
            .format(java.util.Date(stream.startedAt))
    }
    val shareTitle = stringResource(R.string.rt_share_title)
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isNow) LiveMark()
            Text(whenText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.weight(1f))
            Text(
                text = if (isNow) stringResource(R.string.rt_stream_now) else pluralStringResource(R.plurals.rt_days_left, days, days),
                fontSize = 12.sp, color = SecondaryLabel,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(WitnessRed)
                    .clickable { openWatchLink(context, stream.link) },
            ) {
                Text(
                    stringResource(if (isNow) R.string.rt_watch_live else R.string.rt_watch),
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
                )
            }
            Row(
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.12f))
                    .clickable { shareWatchLink(context, stream.link, shareTitle) },
            ) {
                Icon(Icons.Filled.Share, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(6.dp))
                Text(stringResource(R.string.rt_share), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            }
        }
    }
}

private fun openWatchLink(context: Context, link: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun shareWatchLink(context: Context, link: String, title: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
    runCatching { context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

// -------------------------------------------------------------------- the page

/**
 * What Realtime is and how it works. Opens from the Home switch and Settings,
 * and by itself after a recording that crossed the free-minutes marks
 * ([prompt]). It is also where Witness Realtime is bought, through Google Play.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RealtimeAboutScreen(prompt: RealtimeStatus.Prompt?, onDismiss: () -> Unit) {
    BackHandler { onDismiss() }
    val subscribedNow by ProEntitlement.isRealtime.collectAsState()
    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black, titleContentColor = Color.White),
                title = {},
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.rt_close), tint = Color.White)
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        ) {
            if (prompt != null) {
                val used = prompt == RealtimeStatus.Prompt.USED
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 20.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        stringResource(if (used) R.string.rt_prompt_used_title else R.string.rt_prompt_half_title),
                        fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
                    )
                    Text(
                        stringResource(if (used) R.string.rt_prompt_used_body else R.string.rt_prompt_half_body),
                        fontSize = 14.sp, color = Color.White.copy(alpha = 0.75f),
                    )
                }
            }
            Box(Modifier.padding(bottom = 16.dp)) { LiveMark(large = true) }
            Text(stringResource(R.string.rt_about_title), fontSize = 32.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text(
                stringResource(R.string.rt_about_tagline),
                fontSize = 20.sp, color = Color.White.copy(alpha = 0.85f),
                modifier = Modifier.padding(top = 9.dp),
            )

            AboutTitle(R.string.rt_about_cloud_title)
            AboutBody(stringResource(R.string.rt_about_cloud_body))
            Spacer(Modifier.size(18.dp))
            RealtimePurchaseSection()

            AboutTitle(R.string.rt_about_how_title)
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                AboutStep(1, R.string.rt_about_step1)
                AboutStep(2, R.string.rt_about_step2)
                AboutStep(3, R.string.rt_about_step3)
            }

            AboutTitle(R.string.rt_about_get_title)
            Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                AboutRow(Icons.Filled.Sensors, R.string.rt_about_get1)
                AboutRow(Icons.Filled.Link, R.string.rt_about_get2)
                AboutRow(Icons.Filled.Lock, R.string.rt_about_get3)
                AboutRow(Icons.Filled.Shield, R.string.rt_about_get4)
                AboutRow(Icons.Filled.CloudOff, R.string.rt_footer_only)
            }

            AboutTitle(R.string.rt_why_title)
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                AboutRow(Icons.Filled.Cloud, R.string.rt_why1)
                AboutRow(Icons.Filled.Storage, R.string.rt_why2)
                AboutRow(Icons.Filled.PanTool, R.string.rt_why3)
                AboutRow(Icons.Filled.Favorite, R.string.rt_why4)
            }

            AboutTitle(R.string.rt_about_free_title)
            AboutBody(stringResource(R.string.rt_about_free_body))
            val freeSeconds by RealtimeStatus.freeSecondsRemaining.collectAsState()
            if (!subscribedNow) {
                Text(
                    stringResource(R.string.rt_free_line, (freeSeconds / 60).toInt()),
                    fontSize = 14.sp, color = Color.White.copy(alpha = 0.55f),
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            RealtimeLegalFooter(Modifier.padding(top = 26.dp, bottom = 40.dp))
        }
    }
}

/**
 * Sign-up for Witness Realtime: the two plans from Google Play (yearly
 * preselected, as on iOS), one button, restore, and the manage link once
 * subscribed. Prices come from Play, so they are right in every currency.
 */
@Composable
private fun RealtimePurchaseSection() {
    val activity = LocalContext.current as? android.app.Activity
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val subscribed by ProEntitlement.isRealtime.collectAsState()
    val product by ProEntitlement.realtime.collectAsState()
    val unavailable by ProEntitlement.realtimeUnavailable.collectAsState()
    val storeUnavailable by ProEntitlement.storeUnavailable.collectAsState()
    val working by ProEntitlement.isWorking.collectAsState()
    var yearly by remember { mutableStateOf(true) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when {
            subscribed -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = WitnessGreen, modifier = Modifier.size(22.dp))
                    Text(stringResource(R.string.rt_active), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = WitnessGreen)
                }
                Text(
                    stringResource(R.string.rt_manage),
                    fontSize = 15.sp, color = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.clickable { ProEntitlement.openRealtimeManagement(context) }.padding(vertical = 8.dp),
                )
            }
            product != null -> {
                val yearlyPrice = ProEntitlement.realtimePrice(ProEntitlement.REALTIME_YEARLY_PLAN)
                val monthlyPrice = ProEntitlement.realtimePrice(ProEntitlement.REALTIME_MONTHLY_PLAN)
                // "Save 33%" from the two real prices, so it stays right in every currency.
                val saving = if (yearlyPrice != null && monthlyPrice != null && monthlyPrice.micros > 0) {
                    val full = monthlyPrice.micros * 12.0
                    if (full > yearlyPrice.micros) (((full - yearlyPrice.micros) / full) * 100).roundToInt() else null
                } else null
                if (yearlyPrice != null) {
                    val perMonth = java.text.NumberFormat.getCurrencyInstance().let { f ->
                        runCatching {
                            f.currency = java.util.Currency.getInstance(
                                product?.subscriptionOfferDetails?.firstOrNull { it.basePlanId == ProEntitlement.REALTIME_YEARLY_PLAN }
                                    ?.pricingPhases?.pricingPhaseList?.lastOrNull()?.priceCurrencyCode
                            )
                            f.format(yearlyPrice.micros / 12_000_000.0)
                        }.getOrNull()
                    }
                    PlanCard(
                        selected = yearly,
                        title = stringResource(R.string.rt_plan_yearly),
                        price = stringResource(R.string.rt_plan_per_year, yearlyPrice.formatted),
                        note = perMonth?.let { stringResource(R.string.rt_plan_yearly_note, it) } ?: stringResource(R.string.rt_plan_monthly_note),
                        badge = saving?.let { stringResource(R.string.rt_plan_save, it) },
                    ) { yearly = true }
                }
                if (monthlyPrice != null) {
                    PlanCard(
                        selected = !yearly || yearlyPrice == null,
                        title = stringResource(R.string.rt_plan_monthly),
                        price = stringResource(R.string.rt_plan_per_month, monthlyPrice.formatted),
                        note = stringResource(R.string.rt_plan_monthly_note),
                        badge = null,
                    ) { yearly = false }
                }
                HeroPillButton(
                    text = stringResource(R.string.rt_start),
                    enabled = !working,
                    onClick = { activity?.let { ProEntitlement.launchRealtimePurchase(it, yearly = yearly && yearlyPrice != null) } },
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            unavailable || storeUnavailable -> {
                Text(stringResource(R.string.rt_plans_unavailable), fontSize = 15.sp, color = WitnessOrange)
                Text(
                    stringResource(R.string.rt_try_again),
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
                    modifier = Modifier.clickable { scope.launch { ProEntitlement.loadProducts() } }.padding(vertical = 6.dp),
                )
            }
            else -> CircularProgressIndicator(
                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp).size(24.dp),
                color = Color.White,
            )
        }
        if (!subscribed) {
            Box(
                modifier = Modifier.fillMaxWidth().clickable(enabled = !working) { scope.launch { ProEntitlement.restore() } }.padding(top = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.paywall_restore), fontSize = 15.sp, color = Color.White.copy(alpha = 0.6f))
            }
        }
    }
}

@Composable
private fun PlanCard(selected: Boolean, title: String, price: String, note: String, badge: String?, onSelect: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = if (selected) 0.10f else 0.04f))
            .border(
                BorderStroke(if (selected) 2.dp else 1.dp, if (selected) WitnessRed else Color.White.copy(alpha = 0.15f)),
                RoundedCornerShape(16.dp),
            )
            .clickable(onClick = onSelect)
            .padding(16.dp),
    ) {
        Icon(
            if (selected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (selected) WitnessRed else Color.White.copy(alpha = 0.4f),
            modifier = Modifier.size(22.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                if (badge != null) {
                    Text(
                        badge, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1,
                        modifier = Modifier.clip(CircleShape).background(WitnessRed).padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }
            }
            Text(note, fontSize = 13.sp, color = Color.White.copy(alpha = 0.6f))
        }
        Text(price, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
    }
}

/** What Play policy expects beside a subscription: renewal terms, and links to the terms and privacy policy. */
@Composable
private fun RealtimeLegalFooter(modifier: Modifier = Modifier) {
    val uriHandler = LocalUriHandler.current
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.rt_legal_footer), fontSize = 12.sp, color = Color.White.copy(alpha = 0.45f))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                stringResource(R.string.legal_terms_of_use), fontSize = 12.sp, fontWeight = FontWeight.Medium,
                color = Color.White.copy(alpha = 0.6f),
                modifier = Modifier.clickable { uriHandler.openUri("https://play.google.com/about/play-terms/") },
            )
            Text(
                stringResource(R.string.legal_privacy_policy), fontSize = 12.sp, fontWeight = FontWeight.Medium,
                color = Color.White.copy(alpha = 0.6f),
                modifier = Modifier.clickable { uriHandler.openUri("https://witnesscamera.com/privacy") },
            )
        }
    }
}

@Composable
private fun AboutTitle(res: Int) {
    Text(
        stringResource(res),
        fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White,
        modifier = Modifier.padding(top = 30.dp, bottom = 12.dp),
    )
}

@Composable
private fun AboutBody(text: String) {
    Text(text, fontSize = 16.sp, color = Color.White.copy(alpha = 0.8f))
}

@Composable
private fun AboutStep(number: Int, res: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(28.dp).clip(CircleShape).background(WitnessRed),
        ) { Text(number.toString(), fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White) }
        Text(stringResource(res), fontSize = 16.sp, color = Color.White.copy(alpha = 0.85f), modifier = Modifier.weight(1f))
    }
}

@Composable
private fun AboutRow(icon: ImageVector, res: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = WitnessRed, modifier = Modifier.size(24.dp))
        Text(stringResource(res), fontSize = 16.sp, color = Color.White.copy(alpha = 0.85f), modifier = Modifier.weight(1f))
    }
}
