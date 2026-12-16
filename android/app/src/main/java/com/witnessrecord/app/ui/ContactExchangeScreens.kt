package com.witnessrecord.app.ui

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.witnessrecord.app.R
import com.witnessrecord.app.live.ContactExchange
import com.witnessrecord.app.live.PendingInvites
import com.witnessrecord.app.live.PushRegistry
import com.witnessrecord.app.live.PushTest
import com.witnessrecord.app.model.EmergencyContact
import com.witnessrecord.app.ui.theme.SecondaryLabel
import com.witnessrecord.app.ui.theme.WitnessGreen
import com.witnessrecord.app.ui.theme.WitnessOrange
import com.witnessrecord.app.ui.theme.WitnessRed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Screens for adding each other as emergency contacts by QR code. The iOS
// build's ContactExchangeViews; see ContactExchange for how it works.

/**
 * Shows your contact card as a QR code and waits for the person who scans it
 * to send theirs back. [onContactsChanged] runs after someone is added.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MyContactCodeScreen(onDismiss: () -> Unit, onContactsChanged: () -> Unit) {
    BackHandler { onDismiss() }
    val context = LocalContext.current
    var editing by remember { mutableStateOf(ContactExchange.myCard?.isValid != true) }
    var includePhone by remember { mutableStateOf(ContactExchange.includePhone) }
    var offer by remember { mutableStateOf<ContactExchange.Offer?>(null) }
    var reply by remember { mutableStateOf<ContactExchange.Card?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var scanned by remember { mutableStateOf<ContactExchange.Incoming?>(null) }
    var registered by remember { mutableStateOf(PushRegistry.isRegistered) }

    fun refreshOffer() {
        offer = ContactExchange.sharedCard?.let { ContactExchange.makeOffer(it) }
    }

    scanned?.let { incoming ->
        AddScannedContactScreen(incoming = incoming, onFinish = {
            scanned = null
            onContactsChanged()
        })
        return
    }

    // Showing your code makes you someone's emergency contact: set up in-app
    // live alerts first so the code can carry them.
    LaunchedEffect(Unit) {
        if (!PushRegistry.isRegistered) {
            PushRegistry.ensureRegistered(context)
            registered = PushRegistry.isRegistered
        }
        if (!editing) refreshOffer()
    }

    // Checks for a reply while the code is on screen, then makes a new code
    // for the next person (one reply per code).
    LaunchedEffect(offer?.code) {
        val current = offer ?: return@LaunchedEffect
        while (true) {
            delay(2000)
            val card = withContext(Dispatchers.IO) { runCatching { ContactExchange.fetchReply(current) }.getOrNull() }
            if (card != null) {
                reply = card
                note = null
                refreshOffer()
                return@LaunchedEffect
            }
        }
    }

    reply?.let { r ->
        val added = stringResource(R.string.cx_added, r.name)
        AlertDialog(
            onDismissRequest = { reply = null },
            title = { Text(stringResource(R.string.cx_reply_title, r.name)) },
            text = { Text(stringResource(R.string.cx_reply_body, r.email)) },
            confirmButton = {
                TextButton(onClick = {
                    ContactExchange.add(context, r)
                    note = added
                    reply = null
                    onContactsChanged()
                }) { Text(stringResource(R.string.cx_add_name, r.name)) }
            },
            dismissButton = { TextButton(onClick = { reply = null }) { Text(stringResource(R.string.cx_not_now)) } },
        )
    }

    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black, titleContentColor = Color.White),
                title = {
                    Text(stringResource(if (editing) R.string.cx_title_card else R.string.cx_title_code), fontSize = 18.sp)
                },
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cx_done), tint = Color.White)
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (editing) {
                MyCardForm(
                    includePhone = includePhone,
                    onIncludePhone = { includePhone = it },
                    onDone = { card ->
                        ContactExchange.myCard = card
                        ContactExchange.includePhone = includePhone
                        editing = false
                        refreshOffer()
                    },
                )
                return@Column
            }

            val image = remember(offer?.url) { offer?.let { qrBitmap(it.url) } }
            if (image != null) {
                Box(Modifier.background(Color.White, RoundedCornerShape(18.dp)).padding(14.dp)) {
                    Image(image, contentDescription = null, filterQuality = FilterQuality.None, modifier = Modifier.widthIn(max = 260.dp))
                }
            } else {
                Text(stringResource(R.string.cx_no_relay), color = SecondaryLabel, textAlign = TextAlign.Center)
            }

            ContactExchange.sharedCard?.let { shared ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(shared.name, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Text(shared.email, color = SecondaryLabel)
                    shared.phone?.let { Text(it, color = SecondaryLabel) }
                }
            }

            if (!ContactExchange.myCard?.phone.isNullOrBlank()) {
                PhoneToggle(includePhone) {
                    includePhone = it
                    ContactExchange.includePhone = it
                    refreshOffer()
                }
            }

            val currentNote = note
            if (currentNote != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = WitnessGreen)
                    Text(currentNote, color = WitnessGreen, fontWeight = FontWeight.SemiBold)
                }
            } else if (offer != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = SecondaryLabel, strokeWidth = 2.dp)
                    Text(stringResource(R.string.cx_waiting), color = SecondaryLabel)
                }
            }

            Text(stringResource(R.string.cx_protect), color = Color.White, fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp, textAlign = TextAlign.Center)
            Text(stringResource(R.string.cx_ask_scan), color = SecondaryLabel, fontSize = 13.sp, textAlign = TextAlign.Center)

            val notCode = stringResource(R.string.cx_not_code)
            val unavailable = stringResource(R.string.cx_scan_unavailable)
            Button(
                onClick = {
                    scanCode(context, onResult = { text ->
                        val incoming = ContactExchange.parse(text)
                        if (incoming != null) scanned = incoming
                        else Toast.makeText(context, notCode, Toast.LENGTH_LONG).show()
                    }, onFailed = { Toast.makeText(context, unavailable, Toast.LENGTH_LONG).show() })
                },
                colors = ButtonDefaults.buttonColors(containerColor = WitnessRed),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.QrCodeScanner, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.cx_scan_instead))
            }
            offer?.let { current ->
                OutlinedButton(
                    onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, current.url)
                        }
                        context.startActivity(Intent.createChooser(send, null))
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.Share, contentDescription = null, tint = Color.White)
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.cx_share_link), color = Color.White)
                }
            }
            TextButton(onClick = { editing = true }) { Text(stringResource(R.string.cx_edit), color = SecondaryLabel) }
        }
    }
}

@Composable
private fun PhoneToggle(on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.cx_include_phone), color = Color.White, modifier = Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = WitnessGreen))
    }
}

/** Your own name, email and (optionally) phone number, as shared on your code. */
@Composable
private fun MyCardForm(includePhone: Boolean, onIncludePhone: (Boolean) -> Unit, onDone: (ContactExchange.Card) -> Unit) {
    val existing = remember { ContactExchange.myCard }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var email by remember { mutableStateOf(existing?.email ?: "") }
    var phone by remember { mutableStateOf(existing?.phone ?: "") }
    val draft = ContactExchange.Card(name.trim(), email.trim(), phone.trim().ifEmpty { null })
    CardFields(name, { name = it }, email, { email = it }, phone, { phone = it })
    if (phone.isNotBlank()) PhoneToggle(includePhone, onIncludePhone)
    Text(stringResource(R.string.cx_card_footer), color = SecondaryLabel, fontSize = 13.sp)
    Button(
        onClick = { onDone(draft) },
        enabled = draft.isValid,
        colors = ButtonDefaults.buttonColors(containerColor = WitnessRed),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.cx_show_code)) }
}

@Composable
private fun CardFields(
    name: String, onName: (String) -> Unit,
    email: String, onEmail: (String) -> Unit,
    phone: String, onPhone: (String) -> Unit,
) {
    DarkTextField(value = name, onValueChange = onName, placeholder = stringResource(R.string.cx_your_name),
        modifier = Modifier.fillMaxWidth())
    DarkTextField(value = email, onValueChange = onEmail, placeholder = stringResource(R.string.cx_your_email),
        keyboardType = KeyboardType.Email, modifier = Modifier.fillMaxWidth())
    DarkTextField(value = phone, onValueChange = onPhone, placeholder = stringResource(R.string.cx_your_phone),
        keyboardType = KeyboardType.Phone, modifier = Modifier.fillMaxWidth())
}

/**
 * Shown after scanning a code in the app, or when a contact link opens Witness
 * from the camera or a message.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddScannedContactScreen(incoming: ContactExchange.Incoming, onFinish: () -> Unit) {
    BackHandler { onFinish() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val card = incoming.card
    val existing = remember {
        EmergencyContact.load(context).any { it.email?.trim()?.lowercase() == card.email.trim().lowercase() }
    }
    val needsMyCard = remember { ContactExchange.myCard?.isValid != true }
    var sendMine by remember { mutableStateOf(true) }
    var myName by remember { mutableStateOf(ContactExchange.myCard?.name ?: "") }
    var myEmail by remember { mutableStateOf(ContactExchange.myCard?.email ?: "") }
    var myPhone by remember { mutableStateOf(ContactExchange.myCard?.phone ?: "") }
    var includePhone by remember { mutableStateOf(ContactExchange.includePhone) }
    var working by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf<String?>(null) }
    var sendFailed by remember { mutableStateOf(false) }
    val myDraft = ContactExchange.Card(myName.trim(), myEmail.trim(), myPhone.trim().ifEmpty { null })

    val addedText = stringResource(R.string.cx_added, card.name)
    val updatedText = stringResource(R.string.cx_updated, card.name)
    val askedBack = stringResource(R.string.cx_asked_back)

    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black, titleContentColor = Color.White),
                title = { Text(stringResource(R.string.cx_add_title), fontSize = 18.sp) },
                navigationIcon = {
                    IconButton(onClick = onFinish) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cx_cancel), tint = Color.White)
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.size(64.dp).background(Color(0xFF4D4D4D), CircleShape), contentAlignment = Alignment.Center) {
                Text(card.initials, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            }
            Text(card.name, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(card.email, color = SecondaryLabel)
            card.phone?.let { Text(it, color = SecondaryLabel) }

            val finished = done
            if (finished != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = WitnessGreen)
                    Text(finished, color = WitnessGreen)
                }
                if (sendFailed) {
                    Text(stringResource(R.string.cx_send_failed, card.name), color = WitnessOrange, textAlign = TextAlign.Center)
                }
                Button(onClick = onFinish, colors = ButtonDefaults.buttonColors(containerColor = WitnessRed),
                    modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.cx_done)) }
                return@Column
            }

            Text(
                if (existing) stringResource(R.string.cx_already) else stringResource(R.string.cx_will_get, card.name),
                color = SecondaryLabel, fontSize = 13.sp, textAlign = TextAlign.Center,
            )

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.cx_send_mine, card.name), color = Color.White, modifier = Modifier.weight(1f))
                Switch(checked = sendMine, onCheckedChange = { sendMine = it },
                    colors = SwitchDefaults.colors(checkedTrackColor = WitnessGreen))
            }
            if (sendMine && needsMyCard) {
                CardFields(myName, { myName = it }, myEmail, { myEmail = it }, myPhone, { myPhone = it })
            }
            if (sendMine && myPhone.isNotBlank()) PhoneToggle(includePhone) { includePhone = it }
            if (sendMine) {
                Text(stringResource(R.string.cx_send_footer, card.name), color = SecondaryLabel, fontSize = 13.sp)
            }

            Button(
                onClick = {
                    working = true
                    scope.launch {
                        val result = ContactExchange.add(context, card)
                        var sent = false
                        if (sendMine) {
                            if (needsMyCard) ContactExchange.myCard = myDraft
                            ContactExchange.includePhone = includePhone
                            if (!PushRegistry.isRegistered) PushRegistry.ensureRegistered(context)
                            ContactExchange.sharedCard?.let { mine ->
                                sent = withContext(Dispatchers.IO) {
                                    runCatching { ContactExchange.sendReply(mine, incoming) }.isSuccess
                                }
                                sendFailed = !sent
                            }
                        }
                        working = false
                        val base = if (result == ContactExchange.AddResult.ADDED) addedText else updatedText
                        done = if (sent) "$base\n$askedBack" else base
                    }
                },
                enabled = !working && (!sendMine || myDraft.isValid),
                colors = ButtonDefaults.buttonColors(containerColor = WitnessRed),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(if (existing) R.string.cx_update_contact else R.string.cx_add_contact), fontWeight = FontWeight.SemiBold)
                if (working) {
                    Spacer(Modifier.size(8.dp))
                    CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                }
            }
            TextButton(onClick = onFinish) { Text(stringResource(R.string.cx_cancel), color = SecondaryLabel) }
        }
    }
}

/**
 * Under each contact: whether they get instant alerts in the app, with a test
 * alert, or "Email only" with an invite to pair. [onNeedsCard] opens your own
 * contact card when there isn't one yet (an invite needs it).
 */
@Composable
fun ContactAlertStatusRow(contact: EmergencyContact, onNeedsCard: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember(contact.id) { mutableStateOf(0) } // 0 idle, 1 working, 2 sent, 3 failed
    val appName = stringResource(R.string.app_name)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (contact.hasInstantAlerts) {
            Icon(androidx.compose.material.icons.Icons.Filled.NotificationsActive, contentDescription = null,
                tint = WitnessGreen, modifier = Modifier.size(16.dp))
            Text(stringResource(R.string.ca_instant), color = WitnessGreen, fontSize = 13.sp)
            when (state) {
                2 -> Text(stringResource(R.string.ca_test_sent), color = SecondaryLabel, fontSize = 13.sp)
                3 -> Text(stringResource(R.string.ca_couldnt_send), color = WitnessOrange, fontSize = 13.sp)
                else -> Text(
                    stringResource(R.string.ca_send_test), color = WitnessRed, fontSize = 13.sp,
                    modifier = Modifier.clickable(enabled = state == 0) {
                        state = 1
                        scope.launch { state = if (PushTest.send(contact, appName)) 2 else 3 }
                    },
                )
            }
        } else {
            Icon(androidx.compose.material.icons.Icons.Filled.Email, contentDescription = null,
                tint = SecondaryLabel, modifier = Modifier.size(16.dp))
            Text(stringResource(R.string.ca_email_only), color = SecondaryLabel, fontSize = 13.sp)
            if (state == 3) {
                Text(stringResource(R.string.ca_couldnt_send), color = WitnessOrange, fontSize = 13.sp)
            } else {
                Text(
                    stringResource(R.string.ca_invite), color = WitnessRed, fontSize = 13.sp,
                    modifier = Modifier.clickable(enabled = state != 1) {
                        if (ContactExchange.myCard?.isValid != true) { onNeedsCard(); return@clickable }
                        state = 1
                        scope.launch {
                            val link = PendingInvites.makeLink(context, contact.id)
                            if (link == null) { state = 3; return@launch }
                            state = 0
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, context.getString(R.string.ca_share_message, link))
                            }
                            context.startActivity(Intent.createChooser(send, null))
                        }
                    },
                )
            }
            if (state == 1) CircularProgressIndicator(Modifier.size(12.dp), color = SecondaryLabel, strokeWidth = 2.dp)
        }
    }
}
