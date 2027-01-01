package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.frontend.InstalledPrograms
import com.droiddeck.launcher.frontend.Library
import java.io.File

@DroidDeckPreviews
@Composable
internal fun RunInstaller() = PreviewHost {
    InstallerDialog(File("Downloads/npp.8.7.Installer.x64.exe"), onRun = {}, onAdd = {}, onDismiss = {})
}

@DroidDeckPreviews
@Composable
internal fun AddInstalled() = PreviewHost {
    val programs = listOf("Notepad++" to "notepad++.exe", "7-Zip File Manager" to "7zFM.exe")
        .map { (name, exe) -> InstalledPrograms.Program(name, File(exe), "") }
    InstalledProgramsDialog(InstalledOffer(File("pfx"), programs), onAdd = {}, onDismiss = {})
}

@DroidDeckPreviews
@Composable
internal fun SteamGameProgram() = PreviewHost {
    val folder = File("common/Skyrim Special Edition")
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GameProgramPanel(Library.SteamGame(489830, "Skyrim", null, "Steam", gameFiles = folder), folder)
        Column(Modifier.fillMaxWidth().tabPanel(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SectionLabel(stringResource(R.string.trainer_title))
            TrainerRows(folder, panel = true)
        }
    }
}

internal val windowsProgramsPreviewCases = listOf(
    PreviewCase("run-installer") { RunInstaller() },
    PreviewCase("add-installed-programs") { AddInstalled() },
    PreviewCase("steam-game-program") { SteamGameProgram() },
)
