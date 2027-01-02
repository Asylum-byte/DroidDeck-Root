package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.frontend.Library
import com.droiddeck.launcher.frontend.SteamActivity
import com.droiddeck.launcher.session.SessionState
import com.droiddeck.launcher.stores.GameFacts
import com.droiddeck.launcher.stores.GameInfo
import com.droiddeck.launcher.stores.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun infoKey(game: Library.SteamGame?, store: Store?, id: String?, title: String): GameInfo.Key? {
    val steamApp = when {
        game != null && Library.fromSteamClient(game) && game.appId > 0 -> game.appId.toLong()
        store == Store.STEAM -> id?.toLongOrNull() ?: 0L
        else -> 0L
    }
    return when {
        steamApp > 0 -> GameInfo.Key(Store.STEAM, "$steamApp", title, steamAppId = steamApp)
        store != null && !id.isNullOrBlank() -> GameInfo.Key(store, id, title)
        title.isBlank() || game == null -> null
        else -> GameInfo.Key(null, null, title, exactOnly = true)
    }
}

@Composable
internal fun rememberGameInfo(key: GameInfo.Key?): GameInfo.Info? {
    val ctx = LocalContext.current.applicationContext
    var info by remember(key) { mutableStateOf(key?.let { GameInfo.peek(it) }) }
    LaunchedEffect(key) {
        if (key == null) return@LaunchedEffect
        if (info == null) info = withContext(Dispatchers.IO) { GameInfo.cached(ctx, key) }
        info = withContext(Dispatchers.IO) { runCatching { GameInfo.load(ctx, key) }.getOrNull() } ?: info
    }
    return info
}

@Composable
internal fun rememberCompat(steamAppId: Long?): GameInfo.Compat? {
    val ctx = LocalContext.current.applicationContext
    var compat by remember(steamAppId) { mutableStateOf(steamAppId?.let { GameInfo.peekCompat(it) }) }
    LaunchedEffect(steamAppId) {
        if (steamAppId != null) compat = withContext(Dispatchers.IO) { runCatching { GameInfo.compat(ctx, steamAppId) }.getOrNull() } ?: compat
    }
    return compat
}

@Composable
internal fun rememberSteamRecord(game: Library.SteamGame?): SteamActivity.Record? {
    val ctx = LocalContext.current.applicationContext
    val record by produceState<SteamActivity.Record?>(null, game?.appId, game?.lastPlayed, SessionState.running) {
        value = game?.let { withContext(Dispatchers.IO) { SteamActivity.read(ctx, it.appId, it.manifest) } }
    }
    return record
}

/** Steam only answers while it runs; until then the page shows what the client left on disk, and nothing for a game it knows nothing of. */
internal fun steamAchievementState(state: AchievementsState?, game: Library.SteamGame?, record: SteamActivity.Record?): AchievementsState? {
    if (state == null || game == null || !state.list.isNullOrEmpty()) return state
    val known = record?.achievements ?: return null
    return AchievementsState(known.list, null, false, counted = known.unlocked to known.total)
}

/** A store's date in the reader's words. Steam already answers in words, which pass as they are. */
internal fun releasedText(date: String?): String? =
    if (date.isNullOrBlank()) null else GameFacts.releaseLabel(date) ?: date.takeUnless { ISO.containsMatchIn(it) }

private val ISO = Regex("^[0-9]{4}[-./][0-9]{1,2}[-./][0-9]{1,2}")

@Composable
internal fun detailRows(developer: String, publisher: String, released: String, info: GameInfo.Info?, record: SteamActivity.Record?): List<Pair<String, String>> = listOf(
    stringResource(R.string.stores_fact_developer) to developer,
    stringResource(R.string.stores_fact_publisher) to publisher.takeUnless { it.trim().equals(developer.trim(), ignoreCase = true) }.orEmpty(),
    stringResource(R.string.stores_fact_released) to released,
    stringResource(R.string.game_fact_genres) to info?.genres.orEmpty().joinToString(", "),
    stringResource(R.string.game_fact_modes) to info?.modes.orEmpty().joinToString(", "),
    stringResource(R.string.drawer_page_controller) to when (info?.pad) {
        GameInfo.Pad.FULL -> stringResource(R.string.game_pad_full)
        GameInfo.Pad.PARTIAL -> stringResource(R.string.game_pad_partial)
        null -> ""
    },
    stringResource(R.string.store_cloud_saves) to when (record?.cloud) {
        SteamActivity.Cloud.SYNCED -> stringResource(R.string.upd_current_status)
        SteamActivity.Cloud.PENDING -> stringResource(R.string.cloud_never)
        SteamActivity.Cloud.CONFLICT -> stringResource(R.string.cloud_conflict)
        null -> ""
    },
)

@Composable
internal fun gameStats(
    game: Library.SteamGame?, record: SteamActivity.Record?, achievements: AchievementsState?, compat: GameInfo.Compat?, steamAppId: Long,
    scores: GameScores?, onAchievements: () -> Unit,
): List<GameStat> {
    val context = LocalContext.current
    val ownMinutes = remember(game) { game?.let { com.droiddeck.launcher.session.PlayTime.minutes(context, it) } }
    return buildList {
        (record?.minutes?.takeIf { it > 0 } ?: ownMinutes)?.let { minutes -> add(GameStat(stringResource(R.string.game_stat_playtime)) { StatText(playTime(minutes)) }) }
        game?.let { playedSpan(it.lastPlayed) }?.let { played -> add(GameStat(stringResource(R.string.game_install_played)) { StatText(played.replaceFirstChar { it.uppercase() }) }) }
        if (achievements != null && achievements.total > 0) add(GameStat(stringResource(R.string.achievements_title), onClick = onAchievements) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (achievements.all) Trophy(16.dp)
                StatText(stringResource(R.string.achievements_count_short, achievements.done, achievements.total))
            }
        })
        compat?.deck?.let { deck ->
            add(GameStat(stringResource(R.string.game_stat_deck)) {
                StatText(
                    stringResource(when (deck) {
                        GameInfo.Deck.VERIFIED -> R.string.companion_verified
                        GameInfo.Deck.PLAYABLE -> R.string.game_deck_playable
                        GameInfo.Deck.UNSUPPORTED -> R.string.game_deck_unsupported
                    }),
                    color = when (deck) {
                        GameInfo.Deck.VERIFIED -> metacriticColour(100)
                        GameInfo.Deck.PLAYABLE -> metacriticColour(50)
                        GameInfo.Deck.UNSUPPORTED -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            })
        }
        compat?.protonTier?.takeIf { it.isNotBlank() }?.let { tier ->
            add(GameStat(stringResource(R.string.game_resource_protondb), "https://www.protondb.com/app/$steamAppId") { StatText(tier.replaceFirstChar { it.uppercase() }, tierColour(tier)) })
        }
        addAll(scoreStats(scores))
    }
}

private fun tierColour(tier: String): Color = when (tier) {
    "platinum" -> Color(0xFFB4C7DC)
    "gold" -> Color(0xFFCFB53B)
    "silver" -> Color(0xFFA6A6A6)
    "bronze" -> Color(0xFFCD7F32)
    "borked" -> Color(0xFFFF6874)
    else -> Color(0xFF66CC33)
}
