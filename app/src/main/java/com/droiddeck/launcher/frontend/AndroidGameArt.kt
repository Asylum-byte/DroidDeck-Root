package com.droiddeck.launcher.frontend

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.droiddeck.launcher.HomeApp
import java.io.File

object AndroidGameArt {
    class Art(val cover: File?, val wide: File?)

    internal val SLOTS = listOf(AddedGameArt.Slot.COVER, AddedGameArt.Slot.WIDE)

    var chosen by mutableStateOf<Map<String, Art>>(emptyMap())
        private set

    private val changes = Any()

    private fun root(context: Context) = File(context.filesDir, "android-art")

    private fun dir(context: Context, app: HomeApp.LaunchableApp) = File(root(context), app.key)

    private fun sourceFile(context: Context, app: HomeApp.LaunchableApp, slot: AddedGameArt.Slot) = File(dir(context, app), "source-${slot.key}")

    @Synchronized fun load(context: Context) {
        chosen = root(context).listFiles().orEmpty().filter { it.isDirectory }.flatMap { it.listFiles().orEmpty().toList() }
            .filter { it.isDirectory }.mapNotNull { folder ->
                val art = Art(AddedGameArt.chosen(folder, AddedGameArt.Slot.COVER), AddedGameArt.chosen(folder, AddedGameArt.Slot.WIDE))
                if (art.cover == null && art.wide == null) null else "${folder.parentFile!!.name}/${folder.name}" to art
            }.toMap()
    }

    fun chosenSource(context: Context, app: HomeApp.LaunchableApp, slot: AddedGameArt.Slot): Pair<String, String> {
        val saved = sourceFile(context, app, slot).takeIf { it.isFile }?.readText()?.trim().orEmpty()
        return saved.substringBefore('|') to saved.substringAfter('|', "")
    }

    fun describe(context: Context, app: HomeApp.LaunchableApp): List<AddedGameArt.SlotState> = SLOTS.map { slot ->
        val own = AddedGameArt.chosen(dir(context, app), slot)
        if (own != null) AddedGameArt.SlotState(slot, own, chosenSource(context, app, slot).first.ifEmpty { AddedGameArt.FILE }, true)
        else AddedGameArt.SlotState(slot, null, AddedGameArt.AUTO, false)
    }

    fun choices(context: Context, app: HomeApp.LaunchableApp, slot: AddedGameArt.Slot): AddedGameArt.Choices {
        val folder = dir(context, app).apply { mkdirs() }
        val steamId = AddedGameArt.remembered(File(folder, "steam-appid")) { AddedGameArt.search(app.label) }
        val (images, status) = AddedGameArt.sgdbChoices(context, File(folder, "sgdb-id"), steamId?.toIntOrNull(), app.label, slot)
        return AddedGameArt.Choices(listOfNotNull(steamId?.let { AddedGameArt.steamOption(it, slot) }) + images, status)
    }

    fun choose(context: Context, app: HomeApp.LaunchableApp, slot: AddedGameArt.Slot, option: AddedGameArt.Option): Boolean = synchronized(changes) {
        val folder = dir(context, app)
        val fresh = AddedGameArt.storeNew(folder, slot, option) ?: return false
        val source = sourceFile(context, app, slot)
        val saved = File(folder, source.name + ".tmp")
        if (runCatching { saved.writeText(option.group + "|" + option.full) }.isFailure || !saved.renameTo(source)) {
            saved.delete()
            fresh.delete()
            return false
        }
        AddedGameArt.dropOlder(folder, slot, fresh)
        load(context)
        return true
    }

    fun reset(context: Context, app: HomeApp.LaunchableApp, slot: AddedGameArt.Slot) = synchronized(changes) {
        AddedGameArt.dropOlder(dir(context, app), slot, null)
        sourceFile(context, app, slot).delete()
        load(context)
    }
}
