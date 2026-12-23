package com.fetch.desktop.ui

import androidx.compose.ui.semantics.Role
import com.fetch.desktop.i18n.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fetch.desktop.AppState
import com.fetch.desktop.data.AddonManagementAccess
import com.fetch.desktop.data.givesStreams
import com.fetch.desktop.data.needsEssentialAddonSetup
import com.fetch.tv.domain.model.ExperienceMode

/**
 * The wizard's steps (the TV's FirstRunStep). [INVITE] asks "Have a Fetch invite?"; the answer
 * picks the rest: [PAIR] for someone invited, or [SERVER], [SOURCES] and [EXPERIENCE] for setting
 * it up yourself. Ratings and tracking keys are in Settings, not here.
 */
enum class FirstRunStep(val title: String) {
    INVITE("Start"), PAIR("Sign in"), SERVER("Your Fetch"), SOURCES("Things to play"), EXPERIENCE("Experience")
}

/** The answer to "Have a Fetch invite?". */
enum class FirstRunPath { INVITED, OWN }

/** Opening the wizard again from System › Advanced. */
object FirstRunState {
    var reopens by mutableIntStateOf(0)
        private set

    fun reopen() {
        reopens++
    }

    /** Whether a setup layer covers the window, so the page under it takes no focus. */
    var covering by mutableStateOf(false)
        internal set

    /**
     * The steps for an answer, or for none yet. A profile with limits shouldn't change settings,
     * so it only picks the experience (the TV shows a PIN-gated profile only Experience).
     */
    fun steps(restricted: Boolean, path: FirstRunPath? = null): List<FirstRunStep> = when {
        restricted -> listOf(FirstRunStep.EXPERIENCE)
        path == FirstRunPath.INVITED -> listOf(FirstRunStep.INVITE, FirstRunStep.PAIR)
        path == FirstRunPath.OWN -> listOf(FirstRunStep.INVITE, FirstRunStep.SERVER, FirstRunStep.SOURCES, FirstRunStep.EXPERIENCE)
        else -> listOf(FirstRunStep.INVITE)
    }

    /** Whether a step counts as set up, so its button reads Continue instead of Skip for now. */
    fun isDone(step: FirstRunStep, status: FirstRunStatus): Boolean = when (step) {
        FirstRunStep.INVITE -> false
        FirstRunStep.PAIR, FirstRunStep.SERVER -> status.serverSignedIn
        FirstRunStep.SOURCES -> status.streamAddons > 0 || status.mediaServers.isNotEmpty()
        FirstRunStep.EXPERIENCE -> true
    }
}

/** What is set up so far, shown on the steps (the TV's FirstRunStatus). */
data class FirstRunStatus(
    val serverSignedIn: Boolean = false,
    val streamAddons: Int = 0,
    val mediaServers: List<String> = emptyList()
)

private fun AppState.firstRunStatus() = FirstRunStatus(
    serverSignedIn = website?.isPaired == true,
    streamAddons = addons.count { it.givesStreams() },
    mediaServers = servers.accounts.map { it.name }
)

/**
 * The first-run wizard on a fresh install, and Essential's addon setup after it, over the whole
 * window. A settings file from before Essential mode existed reads as Advanced, so existing users
 * never see the wizard; System › Advanced › First-run setup opens it again.
 */
@Composable
fun FirstRunHost(state: AppState) {
    var wizard by remember { mutableStateOf(state.settings.experience.mode == null) }
    LaunchedEffect(FirstRunState.reopens) { if (FirstRunState.reopens > 0) wizard = true }
    when {
        wizard -> FirstRunWizard(state, onFinished = { mode, explicit ->
            // Finishing the wizard is an answer about setup, so "Set up addons" doesn't follow
            // it as a second interstitial: Home says plainly when nothing can play yet and
            // offers the same setup from there. Only a choice on the Experience step sets the
            // mode outright; Skip and the invite path keep one the account's sync already
            // brought down (Advanced, say) and fill in Essential only when there is none.
            state.updateSettings {
                val chosen = if (explicit) mode else it.experience.mode ?: mode
                it.copy(experience = it.experience.copy(mode = chosen, addonSetupSkipped = true))
            }
            wizard = false
        })
        needsEssentialAddonSetup(
            state.settings.experience,
            state.activeAddons,
            state.addonsLoading,
            AddonManagementAccess.isReadOnly(state.profile)
        ) -> EssentialAddonSetup(state, onSkip = {
            state.updateSettings { it.copy(experience = it.experience.copy(addonSetupSkipped = true)) }
        })
    }
}

/**
 * A full-window layer that keeps clicks from reaching the app underneath. It swallows pointer
 * events without being clickable, so it is not a focus stop: Tab goes to the step's controls,
 * never to the window itself.
 */
@Composable
private fun SetupLayer(content: @Composable () -> Unit) {
    DisposableEffect(Unit) {
        FirstRunState.covering = true
        onDispose { FirstRunState.covering = false }
    }
    Box(
        Modifier.fillMaxSize()
            .background(FetchPalette.Background)
            // A pointer handler of its own is enough to stop events reaching the app below: hit
            // testing stops at the topmost sibling that takes them. Nothing is consumed, so a
            // control on the layer still gets its click after the pointer moves mid-press.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent()
                }
            }
    ) { content() }
}

/**
 * Server → Sources → Metadata → Experience, each with Skip for now, as the TV's
 * FirstRunWizardScreen. Desktop has a keyboard, so each step has its fields right here instead of
 * the TV's phone code. Skipping everything leaves the app as a fresh install: local only, with the
 * default addons, in Essential mode.
 */
@Composable
fun FirstRunWizard(
    state: AppState,
    /** The mode, and whether it was chosen on the Experience step rather than skipped to. */
    onFinished: (ExperienceMode, Boolean) -> Unit,
    initialStep: Int = 0
) {
    val restricted = remember { state.limits.isRestricted }
    var path by remember { mutableStateOf<FirstRunPath?>(null) }
    val steps = FirstRunState.steps(restricted, path)
    var index by remember { mutableIntStateOf(initialStep.coerceIn(0, steps.lastIndex)) }
    val step = steps[index.coerceIn(0, steps.lastIndex)]
    val status = state.firstRunStatus()
    val next: () -> Unit = { if (index < steps.lastIndex) index += 1 else onFinished(ExperienceMode.ESSENTIAL, false) }
    val answer: (FirstRunPath) -> Unit = {
        path = it
        index = 1
    }

    SetupLayer {
        Column(
            verticalArrangement = Arrangement.spacedBy(24.dp),
            modifier = Modifier.fillMaxSize().padding(horizontal = 72.dp, vertical = 48.dp)
        ) {
            // Numbered steps only on the set-it-up-yourself path.
            if (steps.size > 2) StepIndicator(steps, index)
            val scroll = rememberScrollState()
            ScrollbarBox(scroll, Modifier.weight(1f).fillMaxWidth()) {
                Box(Modifier.fillMaxSize().verticalScroll(scroll), contentAlignment = Alignment.CenterStart) {
                    when (step) {
                        FirstRunStep.INVITE -> InviteStep(onAnswer = answer)
                        FirstRunStep.PAIR -> PairStep(state, status)
                        FirstRunStep.SERVER -> ServerStep(state, status)
                        FirstRunStep.SOURCES -> SourcesStep(state, status)
                        FirstRunStep.EXPERIENCE -> ExperienceStep(onChoose = { onFinished(it, true) })
                    }
                }
            }
            state.message?.let { Text(it, color = FetchPalette.TextSecondary) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (index > 0) SecondaryButton("Back", onClick = { index -= 1 })
                if (step == FirstRunStep.INVITE) {
                    // The two cards are the answer; skipping sets nothing up and goes Home.
                    SecondaryButton("Skip for now", onClick = { onFinished(ExperienceMode.ESSENTIAL, false) })
                } else if (step == FirstRunStep.EXPERIENCE) {
                    // The cards are the answer here; skipping takes the recommended one.
                    SecondaryButton("Skip for now", onClick = { onFinished(ExperienceMode.ESSENTIAL, false) })
                } else if (FirstRunState.isDone(step, status)) {
                    PrimaryButton("Continue", icon = null, onClick = next)
                } else {
                    SecondaryButton("Skip for now", onClick = next)
                }
            }
        }
    }
}

@Composable
private fun StepIndicator(steps: List<FirstRunStep>, current: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
        steps.forEachIndexed { i, step ->
            Text(
                "${i + 1}  ${step.title}",
                fontSize = 15.sp,
                fontWeight = if (i == current) FontWeight.Bold else FontWeight.Normal,
                color = when {
                    i == current -> FetchPalette.TextPrimary
                    i < current -> FetchPalette.TextSecondary
                    else -> FetchPalette.TextMuted
                }
            )
        }
    }
}

@Composable
private fun StepIntro(title: String, body: String, modifier: Modifier = Modifier) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = modifier) {
        Text(title, style = MaterialTheme.typography.displaySmall, color = FetchPalette.TextPrimary)
        Text(body, style = MaterialTheme.typography.bodyLarge, color = FetchPalette.TextSecondary)
    }
}

/** A label and what is set up for it; [done] marks it so a glance shows what's left. */
@Composable
private fun StatusLine(label: String, value: String, done: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = FetchPalette.TextSecondary, fontSize = 14.sp)
        Text(
            if (done) "✓ $value" else value,
            fontSize = 17.sp,
            fontWeight = if (done) FontWeight.Bold else FontWeight.Normal,
            color = if (done) FetchPalette.TextPrimary else FetchPalette.TextMuted
        )
    }
}

@Composable
private fun Hint(text: String) = Text(text, color = FetchPalette.TextMuted, fontSize = 14.sp)

// --- Invite ---

/** The first screen: the brand, then one question. */
@Composable
private fun InviteStep(onAnswer: (FirstRunPath) -> Unit) {
    val yesFocus = remember { FocusRequester() }
    // Asked again when the window itself gains focus: a window that opens behind another (or
    // before the system hands it the keyboard) otherwise starts with nothing focused, and the
    // first key press does nothing.
    val windowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused) { if (windowFocused) runCatching { yesFocus.requestFocus() } }
    Row(horizontalArrangement = Arrangement.spacedBy(64.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                FetchMark(size = 64.dp)
                FetchWordmark(height = com.fetch.tv.ui.brand.Wordmark.TITLE_HEIGHT_DP.dp)
            }
            Spacer(Modifier.height(12.dp))
            StepIntro(
                tr("Have a Fetch invite?"),
                tr("If someone runs Fetch for your household, sign this computer in to theirs. Your profile, your lists and everything that makes Play work come with it.")
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.weight(1.1f)) {
            ExperienceModeCard(
                tr("Yes, I have an invite"),
                tr("Sign this computer in with a code from your Fetch website. It takes a minute."),
                recommended = false,
                onClick = { onAnswer(FirstRunPath.INVITED) },
                modifier = Modifier.focusRequester(yesFocus)
            )
            ExperienceModeCard(
                tr("Set it up yourself"),
                tr("Use Fetch on this computer on its own, or with a Fetch website you run."),
                recommended = false,
                onClick = { onAnswer(FirstRunPath.OWN) }
            )
        }
    }
}

// --- Pair (the invite path) ---

@Composable
private fun PairStep(state: AppState, status: FirstRunStatus) {
    Row(horizontalArrangement = Arrangement.spacedBy(64.dp), verticalAlignment = Alignment.CenterVertically) {
        val session = state.website?.session
        val signedIn = status.serverSignedIn && session != null
        StepIntro(
            if (signedIn) tr("This computer is signed in") else tr("Sign this computer in"),
            if (signedIn) {
                tr("Your profile and lists are on their way. Continue to Home.")
            } else {
                tr("Pair with a Fetch website for a code, then confirm it on your Fetch website under TV. Your profile and lists arrive a few seconds later.")
            },
            Modifier.weight(1f)
        )
        Column(verticalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.weight(1.2f)) {
            if (signedIn && session != null) {
                StatusLine(tr("Fetch website"), "${session.deviceName} · ${session.serverUrl}", done = true)
            } else {
                AccountPage(state, header = false, firstFocus = remember { FocusRequester() })
            }
        }
    }
}

// --- Server (setting it up yourself) ---

@Composable
private fun ServerStep(state: AppState, status: FirstRunStatus) {
    Row(horizontalArrangement = Arrangement.spacedBy(64.dp), verticalAlignment = Alignment.CenterVertically) {
        StepIntro(
            tr("Connect your own Fetch website"),
            tr("If you run a Fetch website, sign this computer in to it and profiles, kids' limits and watch history stay the same on every screen. Not running one? Skip this. Fetch works on this computer on its own."),
            Modifier.weight(1f)
        )
        Column(verticalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.weight(1.2f)) {
            val session = state.website?.session
            if (status.serverSignedIn && session != null) {
                StatusLine(tr("Fetch website"), "${session.deviceName} · ${session.serverUrl}", done = true)
            } else {
                AccountPage(state, header = false)
            }
        }
    }
}

// --- Sources ---

@Composable
private fun SourcesStep(state: AppState, status: FirstRunStatus) {
    var showServers by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(64.dp), verticalAlignment = Alignment.Top) {
        Column(verticalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.weight(1.3f)) {
            StepIntro(tr("Choose where Fetch finds things to play"), tr("Fetch plays what its addons find. Paste an addon's link; it usually ends in manifest.json."))
            AddonLinkField(state)
            if (state.addons.isNotEmpty()) {
                Text(tr("Installed:") + " " + state.addons.joinToString(", ") { it.displayName }, color = FetchPalette.TextSecondary, fontSize = 14.sp)
            }
            if (showServers) {
                MediaServersPage(state, header = false)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.weight(1f)) {
            StatusLine(
                tr("Addons that play"),
                if (status.streamAddons > 0) "${status.streamAddons} installed" else tr("None yet. Films and shows will list, but won't play."),
                done = status.streamAddons > 0
            )
            StatusLine(
                tr("Media servers"),
                status.mediaServers.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: tr("None yet. Jellyfin, Emby and Plex add your own files."),
                done = status.mediaServers.isNotEmpty()
            )
            if (!showServers) SecondaryButton("Connect a media server", onClick = { showServers = true })
            Hint(tr("Real-Debrid, Premiumize and TorBox sign in on a stream addon's own setup page, which opens in your browser when the addon has one."))
        }
    }
}

/** A manifest link and Install, as Settings › Addons has. Enter installs too. */
@Composable
internal fun AddonLinkField(state: AppState) {
    var url by remember { mutableStateOf("") }
    val install = {
        if (url.isNotBlank()) {
            state.installAddon(url.trim())
            url = ""
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(
            value = url,
            onValueChange = { url = it },
            singleLine = true,
            textStyle = TextStyle(color = FetchPalette.TextPrimary, fontSize = 16.sp),
            cursorBrush = SolidColor(FetchPalette.Accent),
            decorationBox = { field ->
                Box {
                    if (url.isEmpty()) Text("https://example.com/manifest.json", color = FetchPalette.TextMuted, fontSize = 16.sp)
                    field()
                }
            },
            modifier = Modifier.named(tr("Addon link")).weight(1f).widthIn(min = 280.dp)
                .clip(RoundedCornerShape(10.dp)).background(FetchPalette.Surface)
                .border(1.dp, FetchPalette.ControlOutline, RoundedCornerShape(10.dp)).padding(14.dp)
                .onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && e.key == Key.Enter) {
                        install(); true
                    } else false
                }
        )
        PrimaryButton("Install", icon = null, enabled = url.isNotBlank(), onClick = install)
    }
}

// --- Experience ---

@Composable
private fun ExperienceStep(onChoose: (ExperienceMode) -> Unit) {
    val essentialFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { essentialFocus.requestFocus() } }
    Column(verticalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.widthIn(max = 760.dp)) {
        Text(tr("Choose your Fetch experience"), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = FetchPalette.TextPrimary)
        ExperienceModeCard(
            tr("Essential"),
            tr("Focused setup, addons, playback basics, Trakt, and account settings."),
            recommended = true,
            onClick = { onChoose(ExperienceMode.ESSENTIAL) },
            modifier = Modifier.focusRequester(essentialFocus)
        )
        ExperienceModeCard(
            tr("Advanced"),
            tr("Full settings, layout controls, catalog order, Home folders, integrations, and tuning."),
            recommended = false,
            onClick = { onChoose(ExperienceMode.ADVANCED) }
        )
        Text(tr("Start simple or unlock every customization. You can switch anytime in Settings › Advanced."), color = FetchPalette.TextMuted)
    }
}

@Composable
private fun ExperienceModeCard(
    title: String,
    subtitle: String,
    recommended: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    // Keyboard focus draws the same white ring as the pointer's hover, so Tab always shows
    // where it is.
    val focused by interaction.collectIsFocusedAsState()
    val lit = hovered || focused
    val shape = RoundedCornerShape(16.dp)
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.fillMaxWidth().clip(shape)
            .background(if (lit) FetchPalette.SurfaceHigh else FetchPalette.SurfaceRaised)
            .border(if (lit) 2.dp else 1.dp, if (lit) Color.White else FetchPalette.ControlOutline, shape)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(28.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = FetchPalette.TextPrimary)
            if (recommended) {
                Text(
                    tr("Recommended"),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = FetchPalette.TextSecondary,
                    modifier = Modifier.border(1.dp, FetchPalette.TextMuted, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
        Text(subtitle, color = FetchPalette.TextSecondary)
    }
}

// --- Essential addon setup ---

/**
 * "Set up addons", as the TV's EssentialAddonSetupScreen: Essential mode with nothing that plays
 * yet. Install a stream addon's link, or Continue for now.
 */
@Composable
fun EssentialAddonSetup(state: AppState, onSkip: () -> Unit) {
    // It can appear over Home while something there has the focus, and Enter would still press that.
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
    SetupLayer {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
            modifier = Modifier.fillMaxSize().focusRequester(first).focusGroup().padding(72.dp)
        ) {
            Text(tr("Set up addons"), style = MaterialTheme.typography.headlineLarge, color = FetchPalette.TextPrimary)
            Text(tr("Install one addon to start streaming. You can add more later from Addons."), color = FetchPalette.TextSecondary)
            Column(
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(FetchPalette.SurfaceRaised).padding(24.dp)
            ) {
                Text(tr("Install addon"), style = MaterialTheme.typography.titleMedium, color = FetchPalette.TextPrimary)
                AddonLinkField(state)
                Hint(tr("Paste a stream addon's link; it usually ends in manifest.json. Debrid services sign in on the addon's own setup page."))
                if (state.addons.isNotEmpty()) {
                    Text(tr("Installed:") + " " + state.addons.joinToString(", ") { it.displayName }, color = FetchPalette.TextSecondary, fontSize = 14.sp)
                }
            }
            state.message?.let { Text(it, color = FetchPalette.TextSecondary) }
            SecondaryButton("Continue for now", onClick = onSkip)
        }
    }
}
