package com.fetch.tv.ui.screens.setup

import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.core.server.PhoneHubState
import com.fetch.tv.domain.model.ExperienceMode
import com.fetch.tv.ui.screens.account.FetchWebsitePairingContent
import com.fetch.tv.ui.screens.account.FetchWebsiteViewModel
import com.fetch.tv.ui.screens.phone.PhoneAddonConfirmDialog
import com.fetch.tv.ui.screens.phone.PhoneHubViewModel
import com.fetch.tv.ui.screens.settings.SettingsDialogActionButton
import com.fetch.tv.ui.screens.settings.SettingsDialogActionRow
import com.fetch.tv.ui.theme.FetchTheme
import kotlinx.coroutines.launch

/**
 * First run opens on one plain question, "Have a Fetch invite?".
 *
 * - Yes: sign this TV in to that Fetch (QR code or typed code), which brings the profile, its
 *   lists and the household's playback setup, then straight to Home.
 * - No: set it up yourself: your own Fetch website, where Fetch finds things to play, and the
 *   Essential / Advanced choice. The phone code stays live on those steps, so whatever is typed
 *   on the phone shows up as it lands.
 *
 * Every step has Skip for now. Skipping everything leaves the app as a fresh install was before
 * the wizard: local only, with the default addons, in Essential.
 */
@Composable
fun FirstRunWizardScreen(
    onFinished: (ExperienceMode) -> Unit,
    viewModel: FirstRunWizardViewModel = hiltViewModel(),
    phoneHubViewModel: PhoneHubViewModel = hiltViewModel(),
    websiteViewModel: FetchWebsiteViewModel = hiltViewModel()
) {
    val coroutineScope = rememberCoroutineScope()
    var pathName by rememberSaveable { mutableStateOf<String?>(null) }
    val path = pathName?.let(FirstRunPath::valueOf)
    val steps = firstRunSteps(viewModel.restricted, path)
    var stepName by rememberSaveable { mutableStateOf(steps.first().name) }
    val step = FirstRunStep.valueOf(stepName).takeIf { it in steps } ?: steps.first()
    val index = steps.indexOf(step).coerceAtLeast(0)
    val status by viewModel.status.collectAsStateWithLifecycle()
    val phoneState by phoneHubViewModel.state.collectAsStateWithLifecycle()
    val qrCode by phoneHubViewModel.qrCode.collectAsStateWithLifecycle()
    val websiteSession by websiteViewModel.session.collectAsStateWithLifecycle()
    val showPhoneSetup = FirstRunStep.SOURCES in steps

    if (showPhoneSetup) {
        DisposableEffect(phoneHubViewModel) {
            phoneHubViewModel.onScreenOpened()
            onDispose { phoneHubViewModel.onScreenClosed() }
        }
    }

    BackHandler(enabled = index > 0) { stepName = steps[index - 1].name }

    // A second press of Skip / Choose while the first is still saving would otherwise run
    // choose() and onFinished twice and push Home twice. Plain remember (not saveable) so a
    // restored wizard whose save never finished isn't left with every button dead.
    var finishing by remember { mutableStateOf(false) }

    fun finish(mode: ExperienceMode, explicit: Boolean = true) {
        if (finishing) return
        finishing = true
        coroutineScope.launch {
            viewModel.choose(mode, explicit = explicit, invited = path == FirstRunPath.INVITED)
            onFinished(mode)
        }
    }

    // Reads the step when pressed, not when composed: a remembered reference to this function
    // otherwise keeps the first step's index and Skip stops advancing after Sources.
    fun next() {
        val current = steps.indexOf(FirstRunStep.valueOf(stepName)).coerceAtLeast(0)
        val following = steps.getOrNull(current + 1)
        if (following != null) stepName = following.name else finish(ExperienceMode.ESSENTIAL, explicit = false)
    }

    fun answer(answer: FirstRunPath) {
        pathName = answer.name
        stepName = firstRunSteps(viewModel.restricted, answer)[1].name
    }

    FirstRunWizardContent(
        step = step,
        steps = steps,
        status = status,
        qrCode = qrCode,
        phoneState = phoneState,
        websiteSignedIn = websiteSession?.let { stringResource(R.string.website_signed_in_subtitle, it.deviceName, it.serverUrl) },
        serverPairing = { firstFocus ->
            FetchWebsitePairingContent(
                viewModel = websiteViewModel,
                onCancel = null,
                onDone = { next() },
                firstFocus = firstFocus
            )
        },
        onAnswer = { answer(it) },
        onBack = { steps.getOrNull(index - 1)?.let { stepName = it.name } },
        onNext = { next() },
        onChoose = { finish(it) },
        onSkip = { finish(ExperienceMode.ESSENTIAL, explicit = false) }
    )

    if (showPhoneSetup) PhoneAddonConfirmDialog(phoneHubViewModel)
}

/**
 * The wizard without its view models, so it can be rendered with sample state. [serverPairing]
 * is the website pairing UI, which brings its own view model; [websiteSignedIn] replaces it
 * once this TV is signed in.
 */
@Composable
internal fun FirstRunWizardContent(
    step: FirstRunStep,
    steps: List<FirstRunStep>,
    status: FirstRunStatus,
    qrCode: android.graphics.Bitmap?,
    phoneState: PhoneHubState,
    websiteSignedIn: String?,
    serverPairing: @Composable (FocusRequester) -> Unit,
    onAnswer: (FirstRunPath) -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
    onChoose: (ExperienceMode) -> Unit,
    /** Skip for now on the question or the last step: Essential unless a mode is already set. */
    onSkip: () -> Unit = { onChoose(ExperienceMode.ESSENTIAL) }
) {
    val index = steps.indexOf(step)
    val isLast = index == steps.lastIndex
    val primaryFocus = remember(step) { FocusRequester() }
    val continueFocus = remember(step) { FocusRequester() }

    // Land on the step's own first control, or on Skip / Continue when it has none, so the
    // D-pad always has somewhere to start.
    val hasPrimary = when (step) {
        FirstRunStep.INVITE -> true
        FirstRunStep.PAIR, FirstRunStep.SERVER -> websiteSignedIn == null
        FirstRunStep.SOURCES -> false
        FirstRunStep.EXPERIENCE -> true
    }
    LaunchedEffect(step, hasPrimary) {
        (if (hasPrimary) primaryFocus else continueFocus).requestFocusAfterFrames(frames = 0)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = FetchTheme.spacing.screen.horizontal, vertical = FetchTheme.spacing.xxxl),
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xl)
    ) {
        // Numbered steps only on the set-it-up-yourself path; the invite path is one screen
        // after the question and needs no map.
        if (steps.size > 2) StepIndicator(steps = steps, current = step)

        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
            when (step) {
                FirstRunStep.INVITE -> InviteStep(
                    yesFocus = primaryFocus,
                    onAnswer = onAnswer
                )
                FirstRunStep.PAIR -> PairStep(
                    signedIn = websiteSignedIn,
                    pairing = { serverPairing(primaryFocus) }
                )
                FirstRunStep.SERVER -> ServerStep(
                    signedIn = websiteSignedIn,
                    pairing = { serverPairing(primaryFocus) }
                )
                FirstRunStep.SOURCES -> SourcesStep(
                    qrCode = qrCode,
                    phoneState = phoneState,
                    status = status
                )
                FirstRunStep.EXPERIENCE -> ExperienceStep(
                    essentialFocusRequester = primaryFocus,
                    onChoose = onChoose
                )
            }
        }

        SettingsDialogActionRow(horizontalAlignment = Alignment.Start) {
            if (index > 0) {
                SettingsDialogActionButton(text = stringResource(R.string.first_run_back), onClick = onBack)
            }
            if (step == FirstRunStep.INVITE) {
                // The two cards are the answer; skipping sets up nothing and goes Home.
                SettingsDialogActionButton(
                    text = stringResource(R.string.first_run_skip),
                    onClick = onSkip,
                    modifier = Modifier.focusRequester(continueFocus)
                )
            } else if (isLast && step == FirstRunStep.EXPERIENCE) {
                // The cards are the answer here; skipping takes the recommended one.
                SettingsDialogActionButton(
                    text = stringResource(R.string.first_run_skip),
                    onClick = onSkip,
                    modifier = Modifier.focusRequester(continueFocus)
                )
            } else {
                // Once something is set up the same button reads Continue; skipping and
                // continuing both just move on.
                val done = when (step) {
                    FirstRunStep.INVITE -> false
                    FirstRunStep.PAIR, FirstRunStep.SERVER -> websiteSignedIn != null
                    FirstRunStep.SOURCES -> status.streamAddonCount > 0 || status.mediaServers.isNotEmpty()
                    FirstRunStep.EXPERIENCE -> true
                }
                SettingsDialogActionButton(
                    text = stringResource(if (done) R.string.first_run_continue else R.string.first_run_skip),
                    primary = done,
                    onClick = onNext,
                    modifier = Modifier.focusRequester(continueFocus)
                )
            }
        }
    }
}

@Composable
private fun StepIndicator(steps: List<FirstRunStep>, current: FirstRunStep) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.lg),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val currentIndex = steps.indexOf(current)
        steps.forEachIndexed { index, step ->
            val active = index == currentIndex
            Text(
                text = stringResource(R.string.first_run_step_label, index + 1, stringResource(stepTitle(step))),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = if (active) FontWeight.Bold else FontWeight.Normal),
                color = when {
                    active -> FetchTheme.colors.TextPrimary
                    index < currentIndex -> FetchTheme.colors.TextSecondary
                    else -> FetchTheme.colors.TextTertiary
                }
            )
        }
    }
}

private fun stepTitle(step: FirstRunStep): Int = when (step) {
    FirstRunStep.INVITE -> R.string.first_run_step_invite
    FirstRunStep.PAIR -> R.string.first_run_step_pair
    FirstRunStep.SERVER -> R.string.first_run_step_server
    FirstRunStep.SOURCES -> R.string.first_run_step_sources
    FirstRunStep.EXPERIENCE -> R.string.first_run_step_experience
}
