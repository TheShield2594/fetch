package com.fetch.desktop.ui

import com.fetch.desktop.i18n.tr
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fetch.desktop.AppState
import com.fetch.desktop.youtube.YouTubePlayback
import com.fetch.desktop.youtube.YouTubeSettings
import com.fetch.desktop.youtube.label
import com.fetch.tv.data.youtube.SponsorBlockCategory
import com.fetch.tv.data.youtube.SponsorBlockMode
import com.fetch.tv.data.youtube.YouTubeDeviceCode
import java.io.File

/**
 * Settings › YouTube, as on the TV: sign in with a code at youtube.com/activate, pick the channel,
 * then SponsorBlock, quality, autoplay, history, what the feeds leave out, the Home row, DeArrow
 * and Return YouTube Dislike.
 */
@Composable
fun YouTubeSettingsPage(state: AppState) {
    val yt = state.youtube
    val s = state.settings.youtube
    val update: ((YouTubeSettings) -> YouTubeSettings) -> Unit = { change -> state.updateSettings { it.copy(youtube = change(it.youtube)) } }
    PageHeader(
        "YouTube",
        subtitle = "Connect your account to watch your YouTube home feed, subscriptions and history. YouTube appears in the sidebar while it's connected."
    )
    // Only yt-dlp: youtube-dl lacks the options Fetch passes (write-auto-subs, cookies-from-browser).
    val ytDlp = remember { findOnPath("yt-dlp") }
    if (ytDlp == null) {
        SettingsSection(null) {
            SettingsRow(
                "yt-dlp isn't installed",
                "Fetch plays YouTube in mpv, which needs yt-dlp to open videos. Install it (sudo apt install yt-dlp, sudo dnf install yt-dlp, or pipx install yt-dlp)."
            )
        }
    }
    if (state.limits.isRestricted) {
        SettingsSection(null) {
            SettingsRow("Not on this profile", "Profiles with a rating limit, screen time, bedtime or an autoplay cap don't show YouTube, as on the TV.")
        }
        // Nothing else here applies to this profile: no sign-in, no settings under the notice (#895).
        return
    }
    SettingsSection("Account") {
        if (yt.signedIn) {
            // Who and Disconnect, as every account (#900). YouTube keeps nothing to sync.
            ConnectedAccountRow(
                "YouTube account",
                who = yt.accountName,
                name = "YouTube",
                onDisconnect = yt::signOut,
                detail = if (yt.signedOut) "YouTube stopped accepting the sign-in: connect again." else "YouTube is in the sidebar on this profile."
            ) {
                // The channel list folds away again with the same button.
                if (yt.accounts == null && !yt.accountsFailed) SecondaryButton("Switch channel", onClick = yt::loadAccounts)
                else SecondaryButton("Done", onClick = yt::hideAccounts)
            }
            yt.accounts?.let { accounts ->
                val selected = yt.selectedPageId
                accounts.forEach { account ->
                    SettingsRow(
                        account.name ?: "your Google account",
                        account.handle ?: account.email,
                        onClick = {
                            yt.selectAccount(account)
                            yt.hideAccounts()
                        }
                    ) {
                        if (account.pageId == selected) Text(tr("Current"), color = FetchPalette.AccentText, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            if (yt.accountsFailed) SettingsRow("Couldn't load your channels", "Check your connection and try again.")
        } else {
            SettingsRow("Connect YouTube", yt.signInError ?: "Use the code shown on screen at youtube.com/activate") {
                PrimaryButton("Connect", icon = null, onClick = yt::signIn)
            }
        }
    }
    SettingsSection("Playback") {
        SettingsToggle(
            "Skip sponsors",
            "Skips sponsor spots, self-promotion and subscribe reminders that SponsorBlock users have marked",
            s.sponsorBlockEnabled
        ) { on -> update { it.copy(sponsorBlockEnabled = on) } }
        SettingsStepper(
            "Video quality",
            "The highest quality to play, when the video has it",
            s.videoHeight,
            YouTubeSettings.VIDEO_HEIGHT_OPTIONS.map { DropdownOption(it, tr("Up to %1\$sp", it)) }
        ) { height -> update { it.copy(maxVideoHeight = height) } }
        SettingsChoice(
            "Play signed in",
            "Members-only, age-restricted and private videos need a sign-in to play. yt-dlp borrows the YouTube sign-in of the " +
                "browser you pick (close the browser first if it's Chrome-based); Fetch's own sign-in can't be handed to it",
            YouTubePlayback.cookiesBrowser(s),
            listOf(DropdownOption<String?>(null, "Off (signed out)")) + YouTubeSettings.COOKIE_BROWSERS.map { (name, label) -> DropdownOption<String?>(name, label) }
        ) { browser -> update { it.copy(playbackCookiesBrowser = browser) } }
        SettingsToggle("Auto-play next video", "When a video ends, count down ten seconds to YouTube's Up Next pick", s.autoplayEnabled) { on ->
            update { it.copy(autoplayEnabled = on) }
        }
        SettingsToggle(
            "Add to YouTube history",
            "Videos you watch here show up in your YouTube history, and pick up where you left off on other devices",
            s.watchHistoryEnabled
        ) { on -> update { it.copy(watchHistoryEnabled = on) } }
        SettingsToggle(
            "Show dislike counts",
            "Show like and dislike counts in the built-in player, and on mpv's window as a video starts, estimated by Return YouTube Dislike. It's told which videos you play",
            s.returnDislikeEnabled
        ) { on -> update { it.copy(returnDislikeEnabled = on) } }
    }
    if (s.sponsorBlockEnabled) {
        SettingsSection("SponsorBlock segments") {
            SettingsRow(
                "What happens with each kind of segment",
                "Skip jumps past it (in either player; the built-in player offers to go back and watch it). Ask shows a Skip button in the built-in player. " +
                    "Show plays it through, marked on the built-in player's seek bar in its color, as the other kinds are."
            )
            SponsorBlockCategory.entries.forEach { category ->
                SettingsSegmented(
                    category.label.replaceFirstChar { it.titlecase() },
                    null,
                    s.mode(category),
                    SponsorBlockMode.entries.map { DropdownOption(it, it.label) }
                ) { mode -> update { it.withMode(category, mode) } }
            }
        }
    }
    SettingsSection("Feeds") {
        SettingsToggle("Show Shorts", "Include Shorts in your feeds, search results and Up Next", s.showShorts) { on ->
            update { it.copy(showShorts = on) }
        }
        SettingsToggle("Show live streams", "Include streams that are live now in your feeds, search results and Up Next", s.showLive) { on ->
            update { it.copy(showLive = on) }
        }
        SettingsToggle("Hide watched videos", "Leave out videos you've watched to the end. History still lists them", s.hideWatched) { on ->
            update { it.copy(hideWatched = on) }
        }
        SettingsToggle("YouTube row on Home", "Show your newest subscription videos on Fetch's home screen", s.homeRowEnabled) { on ->
            update { it.copy(homeRowEnabled = on) }
        }
        SettingsToggle(
            "Community titles and thumbnails",
            "Show less clickbaity titles and thumbnails that DeArrow users have submitted, where there are any",
            s.deArrowEnabled
        ) { on -> update { it.copy(deArrowEnabled = on) } }
    }
    Text(
        tr(
            "Fetch signs in the way YouTube's TV app does. YouTube can change this without notice, and an account sign-in may not be " +
                "allowed by YouTube's terms. Videos play in mpv through yt-dlp, without ads; captions in your subtitle languages are " +
                "loaded and can be turned on in the player."
        ),
        color = FetchPalette.TextMuted,
        fontSize = 13.sp,
        modifier = Modifier.padding(horizontal = 4.dp)
    )
    yt.pendingCode?.let { code -> YouTubeSignInDialog(code, onCancel = yt::cancelSignIn) }
}

@Composable
private fun YouTubeSignInDialog(code: YouTubeDeviceCode, onCancel: () -> Unit) =
    DeviceCodeDialog(
        title = tr("Connect YouTube"),
        instructions = tr("On your phone or computer, go to %1\$s, then enter this code:", displayHost(code.verificationUrl)),
        code = code.userCode,
        waiting = tr("Waiting for you to approve on YouTube…"),
        openUrl = code.verificationUrl,
        onCancel = onCancel
    )

private fun findOnPath(name: String): String? = System.getenv("PATH").orEmpty()
    .split(File.pathSeparatorChar)
    .filter { it.isNotBlank() }
    .map { File(it, name) }
    .firstOrNull { it.isFile && it.canExecute() }
    ?.absolutePath
