package com.fetch.desktop.ui

import com.fetch.desktop.accessibility.ScreenReader
import com.fetch.desktop.i18n.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.fetch.desktop.data.ProfileLimits
import com.fetch.desktop.parental.Parental
import com.fetch.desktop.parental.PinGate
import com.fetch.tv.core.parental.CertificationLevel
import com.fetch.tv.core.parental.ProfilePinHasher
import com.fetch.desktop.AppState
import com.fetch.desktop.ProfilesState
import com.fetch.desktop.data.DesktopProfile
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage

/** A profile's stored colour, in its current shade (see `profileAvatarColor`); neutral if unreadable. */
fun parseHexColor(hex: String): Color =
    runCatching { Color(com.fetch.tv.domain.model.profileAvatarColor(hex).removePrefix("#").toLong(16).toInt()).copy(alpha = 1f) }
        .getOrDefault(Color(com.fetch.tv.ui.brand.BrandPalette.PROFILE_NEUTRAL))

/**
 * "Who's watching?": pick a profile, or add one. A profile with a PIN asks for it first, and so
 * does one locked behind the main profile's PIN. The profile pointed at shows its background.
 */
@Composable
fun ProfilePicker(profiles: ProfilesState) {
    val scope = rememberCoroutineScope()
    var notice by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf<PinStep?>(null) }
    var nudgeFor by remember { mutableStateOf<DesktopProfile?>(null) }
    var hovered by remember { mutableStateOf<DesktopProfile?>(null) }
    Box(Modifier.fillMaxSize().trackKeyboardFocus().background(FetchPalette.Background), contentAlignment = Alignment.Center) {
        val background = hovered?.profileBackgroundUrl?.takeIf { it.isNotBlank() }
        if (background != null) {
            AsyncImage(background, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(40.dp)) {
            Text(tr("Who's watching?"), style = MaterialTheme.typography.displaySmall, color = Color.White)
            notice?.let { Text(it, color = FetchPalette.TextSecondary, fontSize = 15.sp) }
            profiles.problem?.let { Text(tr(it), modifier = Modifier.widthIn(max = 640.dp), color = FetchPalette.TextSecondary, fontSize = 15.sp) }
            Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                profiles.profiles.forEach { profile ->
                    PickerTile(profile.name, locked = profile.isLocked || profiles.needsParentPinToOpen(profile), onHover = { on ->
                        if (on) hovered = profile else if (hovered?.id == profile.id) hovered = null
                    }, onClick = {
                        val main = profiles.primary
                        when {
                            profile.isLocked -> pin = PinStep.Unlock(profile, "Enter the PIN for ${profile.name}.", "This profile is locked. Enter its PIN to continue.") {
                                profiles.select(profile)
                            }
                            profiles.needsParentPinToOpen(profile) -> pin = PinStep.Unlock(
                                main,
                                "Enter ${main.name}’s PIN to open ${profile.name}.",
                                "Profiles without limits are locked while another profile has them."
                            ) { profiles.select(profile) }
                            else -> profiles.select(profile)
                        }
                    }) { ProfileAvatar(profile, 120.dp) }
                }
                // Adding a profile is the main profile's call when it has a PIN; the TV app allows six.
                if (!profiles.file.isFull) PickerTile(tr("Add profile"), onClick = {
                    val main = profiles.primary
                    if (main.isLocked) {
                        pin = PinStep.Unlock(main, "Enter ${main.name}’s PIN to add a profile.", null) { creating = true }
                    } else {
                        creating = true
                    }
                }) {
                    Box(
                        Modifier.size(120.dp).clip(CircleShape).background(FetchPalette.SurfaceRaised),
                        contentAlignment = Alignment.Center
                    ) { Icon(FetchIcons.Add, contentDescription = null, tint = FetchPalette.TextSecondary, modifier = Modifier.size(48.dp)) }
                }
            }
        }
    }
    if (creating) {
        ProfileSetupEditorDialog(profiles, initial = null, state = null, onDismiss = { creating = false }, onCreated = { created ->
            if (created.limits.isRestricted) nudgeFor = created
        })
    }
    nudgeFor?.let { restricted -> ParentalNudge(profiles, restricted, onSetPin = { pin = it }, onDismiss = { nudgeFor = null }) }
    pin?.let { step -> PinFlow(profiles, step, onStep = { pin = it }) }
}

/**
 * After [restricted] gets limits, as on TV: suggests a PIN on the main profile when it has none
 * (without one anyone can change the limits or switch profiles); with one, offers to lock the
 * profiles that have neither limits nor a PIN, so [restricted] can't open one to skip its limits.
 * Shows nothing when neither applies.
 */
@Composable
fun ParentalNudge(profiles: ProfilesState, restricted: DesktopProfile, onSetPin: (PinStep) -> Unit, onDismiss: () -> Unit) {
    val main = profiles.primary
    val unlocked = profiles.file.unlockedUnrestricted(except = restricted)
    when {
        !main.isLocked -> AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = FetchPalette.SurfaceRaised,
            title = { Text(tr("Protect %1\$s’s limits", restricted.name), color = FetchPalette.TextPrimary) },
            text = {
                Text(
                    tr("Set a PIN on %1\$s. Without one, anyone can change %2\$s’s limits or switch to another profile.", main.name, restricted.name),
                    color = FetchPalette.TextSecondary
                )
            },
            confirmButton = {
                PrimaryButton(tr("Set a PIN on %1\$s", main.name), icon = null, onClick = {
                    onDismiss()
                    onSetPin(PinStep.Create(main))
                })
            },
            dismissButton = { SecondaryButton("Not now", onClick = onDismiss) }
        )
        !profiles.file.lockUnrestrictedProfiles && unlocked.isNotEmpty() -> AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = FetchPalette.SurfaceRaised,
            title = { Text(tr("Lock the other profiles too?"), color = FetchPalette.TextPrimary) },
            text = {
                Text(
                    tr(
                        "%1\$s can open %2\$s and skip every limit, since they have no PIN. Fetch can ask for %3\$s’s PIN to open them instead.",
                        restricted.name, unlocked.joinToString(", ") { it.name }, main.name
                    ),
                    color = FetchPalette.TextSecondary
                )
            },
            confirmButton = {
                PrimaryButton(tr("Ask for %1\$s’s PIN", main.name), icon = null, onClick = {
                    profiles.setLockUnrestrictedProfiles(true)
                    onDismiss()
                })
            },
            dismissButton = { SecondaryButton("Not now", onClick = onDismiss) }
        )
        else -> LaunchedEffect(restricted.id) { onDismiss() }
    }
}

@Composable
private fun PickerTile(
    label: String,
    onClick: () -> Unit,
    locked: Boolean = false,
    onHover: (Boolean) -> Unit = {},
    avatar: @Composable () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    LaunchedEffect(hovered) { onHover(hovered) }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .width(140.dp)
            .fetchClickable(interaction, shape = null, onClick = onClick)
    ) {
        Box(
            Modifier.clip(CircleShape).border(if (hovered) 4.dp else 0.dp, if (hovered) Color.White else Color.Transparent, CircleShape)
                .fetchFocusRing(interaction, CircleShape)
                .padding(6.dp)
        ) { avatar() }
        Text(
            if (locked) "$label  🔒" else label,
            color = if (hovered) Color.White else FetchPalette.TextSecondary,
            fontSize = 18.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Settings › Profiles. The main profile manages everyone; other profiles only themselves. */
@Composable
fun ProfilesSettingsPage(state: AppState) {
    val profiles = state.profiles
    val onMain = state.profile.isPrimary
    var editing by remember { mutableStateOf<DesktopProfile?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<DesktopProfile?>(null) }
    val confirm = rememberConfirm()
    var limiting by remember { mutableStateOf<DesktopProfile?>(null) }
    var pin by remember { mutableStateOf<PinStep?>(null) }
    var activity by remember { mutableStateOf<DesktopProfile?>(null) }
    var copyingTo by remember { mutableStateOf<DesktopProfile?>(null) }
    var nudgeFor by remember { mutableStateOf<DesktopProfile?>(null) }
    PageHeader("Profiles", subtitle = "Each profile has its own Library, Continue Watching, settings and accounts.")
    SettingsSection(null) {
        profiles.profiles.forEach { profile ->
            val isThis = profile.id == state.profile.id
            val canManage = onMain || isThis
            SettingsRow(
                title = if (isThis) tr("%1\$s (this profile)", profile.name) else profile.name,
                description = listOfNotNull(
                    "Main profile".takeIf { profile.isPrimary },
                    if (profile.usesPrimaryAddons || profile.isPrimary) "Main profile's addons" else "Its own addons",
                    "PIN".takeIf { profile.isLocked },
                    "Limits on".takeIf { profile.limits.isRestricted }
                ).joinToString(" · ") { tr(it) }
            ) {
                // Up to an avatar and seven buttons: they wrap onto a second line rather than
                // squeezing the name to nothing at the page's 880 dp (#895).
                @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.widthIn(max = 460.dp)
                ) {
                    ProfileAvatar(profile, 36.dp)
                    if (canManage) {
                        SecondaryButton("Edit", onClick = { editing = profile })
                        // Changing your own PIN asks for it; the main profile can reset anyone else's.
                        val needsOwnPin = profile.isLocked && (isThis || profile.isPrimary)
                        if (!profile.isLocked) {
                            SecondaryButton("Set PIN", onClick = { pin = PinStep.Create(profile) })
                        } else {
                            SecondaryButton("Change PIN", onClick = {
                                pin = if (needsOwnPin) {
                                    PinStep.Unlock(profile, tr("Enter current PIN to change PIN for %1\$s.", profile.name), null) { pin = PinStep.Create(profile) }
                                } else {
                                    PinStep.Create(profile)
                                }
                            })
                            SecondaryButton("Remove PIN", onClick = {
                                confirm.ask(
                                    tr("Remove %1\$s’s PIN?", profile.name),
                                    tr("Anyone can then open %1\$s and change its settings.", profile.name),
                                    "Remove PIN"
                                ) {
                                    if (needsOwnPin) {
                                        pin = PinStep.Unlock(profile, tr("Enter current PIN to remove lock for %1\$s.", profile.name), null) { profiles.setPin(profile, null) }
                                    } else {
                                        profiles.setPin(profile, null)
                                    }
                                }
                            })
                        }
                    }
                    if (canManage) SecondaryButton("Activity", onClick = { activity = profile })
                    if (canManage && profiles.profiles.size > 1) SecondaryButton("Copy settings", onClick = { copyingTo = profile })
                    if (onMain && !profile.isPrimary) {
                        SecondaryButton("Limits", onClick = { limiting = profile })
                        CircleIconButton(FetchIcons.Delete, "Delete", onClick = { deleting = profile }, size = SettingsIconButtonSize)
                    }
                }
            }
        }
    }
    if (onMain) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // A top-level page has no header row for it: its Add is the primary button under the list (#895).
            PrimaryButton("Add profile", onClick = { creating = true }, icon = FetchIcons.Add, enabled = !profiles.file.isFull)
            if (profiles.profiles.size > 1) SecondaryButton("Switch profile", onClick = profiles::switchProfile)
        }
    } else {
        Text(tr("Other profiles, limits and new profiles are managed from the main profile."), color = FetchPalette.TextMuted)
    }
    SettingsSection("At start-up") {
        SettingsToggle(
            "Remember last profile",
            "Skip the profile picker and open the last profile. Turn off to ask for a profile at start-up. A profile with a PIN always asks.",
            profiles.file.rememberLastProfile
        ) { profiles.setRememberLastProfile(it) }
    }
    if (onMain && profiles.profiles.size > 1) {
        SettingsSection("Locks") {
            val main = profiles.primary
            // Without a PIN on the main profile the lock has nothing to ask for, so it can't be
            // turned on: switching it on asks for that PIN first (#895).
            SettingsToggle(
                "Lock profiles without limits",
                if (main.isLocked) {
                    tr("While a profile has limits, profiles with no PIN and no limits ask for %1\$s’s PIN to open, so limits can’t be skipped by switching.", main.name)
                } else {
                    tr("Set a PIN on %1\$s first: while a profile has limits, profiles with no PIN and no limits then ask for it to open.", main.name)
                },
                profiles.file.lockUnrestrictedProfiles && main.isLocked
            ) { on ->
                if (on && !main.isLocked) pin = PinStep.Create(main) else profiles.setLockUnrestrictedProfiles(on)
            }
        }
    }

    if (onMain) BackupSection(state)

    if (creating) {
        ProfileSetupEditorDialog(profiles, initial = null, state = state, onDismiss = { creating = false }, onDone = { state.message = it }, onCreated = { created ->
            if (created.limits.isRestricted) nudgeFor = created
        })
    }
    editing?.let { profile ->
        ProfileSetupEditorDialog(profiles, initial = profile, state = state, onDismiss = { editing = null })
    }
    limiting?.let { profile ->
        LimitsDialog(profile, onDismiss = { limiting = null }, extra = { ProfileTitleListsSection(profiles, profile) }) { limits ->
            limiting = null
            profiles.setLimits(profile, limits)
            if (limits.isRestricted && !profile.limits.isRestricted) nudgeFor = profile.copy(limits = limits)
        }
    }
    nudgeFor?.let { restricted -> ParentalNudge(profiles, restricted, onSetPin = { pin = it }, onDismiss = { nudgeFor = null }) }
    pin?.let { step -> PinFlow(profiles, step, onStep = { pin = it }) }
    activity?.let { ViewingActivityDialog(it, state, onDismiss = { activity = null }) }
    copyingTo?.let { CopySettingsDialog(profiles, it, state, onDismiss = { copyingTo = null }, onDone = { m -> state.message = m }) }
    deleting?.let { profile ->
        ConfirmDialog(
            tr("Delete %1\$s?", profile.name),
            tr("Its Library, Continue Watching and settings are deleted too."),
            "Delete",
            onConfirm = { profiles.delete(profile) },
            onDismiss = { deleting = null }
        )
    }
}

// --- PIN ---

/** One step of a PIN flow: check a PIN, then run [then]; or create a new one (enter, confirm). */
sealed interface PinStep {
    data class Unlock(val profile: DesktopProfile, val heading: String, val support: String?, val then: () -> Unit) : PinStep
    /** [mismatch]: the confirmation didn't match, so this is the second try (#892). */
    data class Create(val profile: DesktopProfile, val mismatch: Boolean = false) : PinStep
    data class Confirm(val profile: DesktopProfile, val first: String) : PinStep
}

@Composable
fun PinFlow(profiles: ProfilesState, step: PinStep, onStep: (PinStep?) -> Unit) {
    var error by remember(step) { mutableStateOf((step as? PinStep.Create)?.takeIf { it.mismatch }?.let { tr("The PINs didn't match. Enter a new PIN again.") }) }
    // Each refusal is said once it's known, also when the words are the same as last time.
    var refusals by remember(step) { mutableStateOf(0) }
    LaunchedEffect(step, refusals) { error?.let(ScreenReader::announce) }
    fun refuse(why: String) {
        error = why
        refusals++
    }
    val scope = rememberCoroutineScope()
    when (step) {
        is PinStep.Unlock -> PinDialog(step.heading, step.support, error, onDismiss = { onStep(null) }) { entered ->
            // A PIN set on another device is checked with the Fetch website.
            error = null
            scope.launch {
                when (val result = profiles.checkPin(step.profile, entered)) {
                    PinGate.Result.Ok -> {
                        onStep(null)
                        step.then()
                    }
                    is PinGate.Result.Wrong -> refuse(
                        result.message.takeIf { it.startsWith("Connect") }?.let { tr(it) } ?: tr("Incorrect PIN for %1\$s. Try again.", step.profile.name)
                    )
                    is PinGate.Result.Locked -> refuse(tr("That’s a few too many tries. Take a break and try again in %1\$s.", com.fetch.tv.core.profile.PinWait.inWords(result.seconds)))
                }
            }
        }
        is PinStep.Create -> PinDialog(
            tr("Create a PIN for %1\$s.", step.profile.name),
            tr("4 to 8 digits. It will be required before opening this profile."),
            error,
            onDismiss = { onStep(null) }
        ) { entered ->
            if (ProfilePinHasher.isValidPin(entered)) onStep(PinStep.Confirm(step.profile, entered)) else refuse(tr("Use 4 to 8 digits."))
        }
        is PinStep.Confirm -> PinDialog(tr("Confirm your new PIN."), tr("Re-enter the same digits to finish setup."), error, onDismiss = { onStep(null) }) { entered ->
            if (entered == step.first) {
                profiles.setPin(step.profile, entered)
                onStep(null)
            } else {
                onStep(PinStep.Create(step.profile, mismatch = true))
            }
        }
    }
}

/** Asks for a PIN: digits only, hidden. */
@Composable
fun PinDialog(heading: String, support: String?, error: String?, onDismiss: () -> Unit, onSubmit: (String) -> Unit) {
    var value by remember(heading) { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(heading) { runCatching { focus.requestFocus() } }
    val submit: () -> Unit = {
        onSubmit(value)
        value = ""
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FetchPalette.SurfaceRaised,
        title = { Text(heading, color = FetchPalette.TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (support != null) Text(support, color = FetchPalette.TextSecondary)
                BasicTextField(
                    value = value,
                    onValueChange = { input -> value = input.filter { it.isDigit() }.take(8) },
                    singleLine = true,
                    textStyle = TextStyle(color = FetchPalette.TextPrimary, fontSize = 28.sp, letterSpacing = 12.sp),
                    cursorBrush = SolidColor(FetchPalette.Accent),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.named(heading).width(260.dp).focusRequester(focus)
                        .clip(RoundedCornerShape(10.dp)).background(FetchPalette.Background)
                        .border(1.dp, FetchPalette.ControlOutline, RoundedCornerShape(10.dp)).padding(14.dp)
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && TextCommit.isEnter(event.key) && value.length >= 4) {
                                submit()
                                true
                            } else false
                        }
                )
                if (error != null) Text(error, color = FetchPalette.Error)
            }
        },
        confirmButton = {
            PrimaryButton("OK", icon = null, enabled = value.length >= 4, onClick = submit)
        },
        dismissButton = { SecondaryButton("Cancel", onClick = onDismiss) }
    )
}

// --- Limits ---

private val DailyChoices: List<Int?> = listOf(null, 30, 60, 90, 120, 180)
private val BedtimeChoices: List<Int?> = listOf(null, 19 * 60, 20 * 60, 21 * 60, 22 * 60)
private val AutoplayChoices: List<Int?> = listOf(null, 1, 2, 3, 5)

private fun minutesLabel(minutes: Int): String = when {
    minutes < 60 -> "$minutes min"
    minutes % 60 == 0 -> "${minutes / 60} h"
    else -> "${minutes / 60} h ${minutes % 60} min"
}

private fun clockLabel(minuteOfDay: Int): String = "%d:%02d".format(minuteOfDay / 60, minuteOfDay % 60)

/** The TV app's limits for a profile, set from the main profile. */
@Composable
fun LimitsDialog(profile: DesktopProfile, onDismiss: () -> Unit, extra: @Composable () -> Unit = {}, onSave: (ProfileLimits) -> Unit) {
    var limits by remember { mutableStateOf(profile.limits) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FetchPalette.SurfaceRaised,
        title = { Text(tr("Limits for %1\$s", profile.name), color = FetchPalette.TextPrimary) },
        text = {
            // Scrolls in a short window: the title lists below can make it taller than the screen.
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.width(560.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())
            ) {
                SettingsToggle(
                    "Kids profile",
                    "A simpler Home: no hero or recommendations, a few rows of bigger cards, and Switch profile first in the sidebar.",
                    limits.kidsProfile
                ) { limits = limits.copy(kidsProfile = it) }
                SettingsChoice(
                    "Maturity rating",
                    "Titles rated above this are hidden and can't be played.",
                    CertificationLevel.fromName(limits.maxRating),
                    Parental.RatingChoices.map { DropdownOption(it, Parental.ratingLabel(it)) }
                ) { limits = limits.copy(maxRating = it?.name) }
                if (limits.maxRating != null) {
                    SettingsToggle(
                        "Allow unrated titles",
                        "Ratings come from your addons, else TMDB (Settings › TMDB). Off hides titles with none.",
                        limits.allowUnrated
                    ) { limits = limits.copy(allowUnrated = it) }
                }
                SettingsStepper(
                    "Daily screen time",
                    null,
                    limits.dailyMinutes,
                    DailyChoices.map { DropdownOption(it, it?.let(::minutesLabel) ?: "No limit") }
                ) { limits = limits.copy(dailyMinutes = it) }
                SettingsStepper(
                    "Bedtime",
                    "No playback from this time until 7:00.",
                    limits.bedtimeStartMinute,
                    BedtimeChoices.map { DropdownOption(it, it?.let(::clockLabel) ?: "Off") }
                ) { limits = limits.copy(bedtimeStartMinute = it) }
                SettingsStepper(
                    "Auto-play in a row",
                    "Episodes Up Next plays before stopping.",
                    limits.autoplayCap,
                    AutoplayChoices.map { DropdownOption(it, it?.toString() ?: "No limit") }
                ) { limits = limits.copy(autoplayCap = it) }
                extra()
            }
        },
        confirmButton = { PrimaryButton("Save", icon = null, onClick = { onSave(limits) }) },
        dismissButton = { SecondaryButton("Cancel", onClick = onDismiss) }
    )
}
