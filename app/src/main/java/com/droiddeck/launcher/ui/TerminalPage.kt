package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R

@Composable
internal fun TerminalPage(s: FrontEndState, a: FrontEndActions, modifier: Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
        PageHeader(stringResource(R.string.rail_terminal))
        SettingsGroup(stringResource(R.string.rail_terminal)) {
            ActionRow(stringResource(R.string.terminal_session), stringResource(R.string.terminal_hint),
                stringResource(R.string.content_open_terminal), { a.onTerminal() }, enabled = !s.busy, main = true)
        }
    }
}
