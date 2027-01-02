package com.droiddeck.launcher.input

import android.content.Context
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class InputLayoutFileTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    @Before fun reset() {
        for (name in listOf("input-profiles", "input-surfaces", "controller")) context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun import(raw: String) = InputLayoutFile.import(context, raw, "Fallback", InputLayoutScreen.MAIN, InputSurfaceStyle(), 1000, 500, 2f)

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun nativeExportKeepsTheWholePadAndOnlyItsOwnImagesAndBindings() {
        val original = InputLibraries.read(context)
        val stock = original.activeLayout(false, InputRole.PRIMARY)!!
        val actions = original.activeBindings(false, InputRole.PRIMARY)
        val file = requireNotNull(InputButtonImages.file(context, "original.png"))
        file.parentFile?.mkdirs()
        val image = android.graphics.Bitmap.createBitmap(560, 280, android.graphics.Bitmap.Config.ARGB_8888)
        file.outputStream().use { assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
        image.recycle()
        val layout = stock.copy(name = "冒险", safeArea = InputSafeArea(false, 6), elements = stock.elements.map {
            if (it.id == "legacy:a") it.copy(opacity = 0f, image = file.name, imageCrop = InputImageCrop(1.2f),
                decoration = InputDecoration(backgroundImage = file.name), turbo = true, turboSettings = TurboSettings(17, 4)) else it
        })
        val bytes = java.io.ByteArrayOutputStream()
        InputLayoutArchive.write(context, bytes, layout, actions)
        assertEquals("冒险.ddlayout", InputLayoutArchive.fileName(layout))
        val (saved, bindings) = InputLayoutArchive.read(context, bytes.toByteArray().inputStream(), InputLayoutScreen.MAIN) {
            error("Unexpected legacy import")
        }!!
        assertNotEquals(layout.id, saved.id)
        assertNotEquals(actions.id, bindings.id)
        assertTrue(bindings.compatible(saved))
        assertEquals(actions.elements, bindings.elements)
        assertEquals(actions.controls, bindings.controls)
        assertEquals(actions.clicks, bindings.clicks)
        assertEquals(layout.safeArea, saved.safeArea)
        assertEquals(layout.elements.size, saved.elements.size)
        val key = saved.elements.single { it.id == "legacy:a" }
        assertNotEquals(file.name, key.image)
        assertEquals(key.image, key.decoration.backgroundImage)
        assertArrayEquals(file.readBytes(), InputButtonImages.file(context, key.image)!!.readBytes())
        assertEquals(0f, key.opacity, 0f)
        assertEquals(InputImageCrop(1.2f), key.imageCrop)
        assertEquals(TurboSettings(17, 4), key.turboSettings)
        InputLibraries.update(context) { it.withLayout(saved).withPreset(bindings) }
        assertEquals(saved, InputLibraries.read(context).layouts.single { it.id == saved.id })
        assertEquals(stock, InputLibraries.read(context).activeLayout(false, InputRole.PRIMARY))
    }

    @Test fun invalidArchiveDoesNotFallBackToImportingPartialControls() {
        val bytes = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(bytes).use {
            it.putNextEntry(java.util.zip.ZipEntry("layout.json"))
            it.write(ByteArray(1_000_001))
        }
        assertThrows(IllegalArgumentException::class.java) {
            InputLayoutArchive.read(context, bytes.toByteArray().inputStream(), InputLayoutScreen.MAIN) {
                error("Unexpected legacy import")
            }
        }
    }

    @Test fun exportThenImportKeepsKeysShapesCentresSizesAndToggles() {
        val keys = LegacyScreenKeyMigration.convert(context,
            "28:0.25,0.6,50::::0.8:2:0:1;29+33:0.7,0.8,40::Find::0.6:3:1:1;103+0+106+0+108+0+105+0:0.5,0.5,80::::1:6:0:1;17+32+31+30:0.2,0.3,70::::1:5:0:1",
            1000, 500, 2f)
        val layout = SavedInputLayout("source", "My layout", keys.map { it.first })
        val bindings = SavedInputBindings("source.bindings", "My layout", false, layout.id, elements = keys.associate { it.first.id to it.second })
        val raw = InputLayoutFile.export(layout, bindings, 1000, 500)!!
        assertEquals("My layout", JSONObject(raw).getString("name"))
        val (imported, actions) = import(raw)!!
        assertEquals("My layout", imported.name)
        assertEquals(InputLayoutScreen.MAIN, imported.screen)
        assertEquals(layout.elements.map { it.kind }, imported.elements.map { it.kind })
        for ((before, after) in layout.elements.zip(imported.elements)) {
            assertEquals(before.x + before.width / 2, after.x + after.width / 2, .002f)
            assertEquals(before.y + before.height / 2, after.y + after.height / 2, .002f)
            assertEquals(before.height, after.height, .005f)
            assertEquals(before.width, after.width, .005f)
            assertEquals(before.toggle, after.toggle)
            assertEquals(before.opacity, after.opacity, .001f)
        }
        assertEquals(InputButtonShape.CIRCLE, imported.elements[0].buttonShape)
        assertEquals(InputButtonShape.RECTANGLE, imported.elements[1].buttonShape)
        assertEquals("Find", imported.elements[1].name)
        val codes = imported.elements.map { actions.action(it) }
        assertEquals(InputAction.Keys(listOf(28)), codes[0])
        assertEquals(InputAction.Keys(listOf(29, 33)), codes[1])
        assertEquals(listOf(103, 106, 108, 105), (codes[2] as InputAction.Directions).let { listOf(it.up, it.right, it.down, it.left) })
        assertEquals(InputAction.Directions(17, 32, 31, 30), codes[3])
        InputLibraries.update(context) { it.withLayout(imported).withPreset(actions).chooseLayout(InputProfile.GAME, InputRole.PRIMARY, imported.id) }
        assertEquals(imported.id, InputLibraries.read(context).layout(InputProfile.GAME, InputRole.PRIMARY)!!.id)
    }

    @Test fun zeroOpacitySurvivesMigrationExportImportAndLibraryReload() {
        val migrated = LegacyScreenKeyMigration.convert(context, "28:0.25,0.6,50::::0:2:0:1", 1000, 500, 2f).single()
        assertEquals(0f, migrated.first.opacity, 0f)
        val button = migrated.first.copy(lockedAspect = 1f)
        val layout = SavedInputLayout("source", "Zero", listOf(button))
        val preset = SavedInputBindings("preset", "Zero", false, layout.id, elements = mapOf(button.id to migrated.second))
        val (imported, bindings) = import(InputLayoutFile.export(layout, preset, 1000, 500)!!)!!
        InputLibraries.update(context) { it.withLayout(imported).withPreset(bindings) }
        val library = InputLibraries.read(context)
        val saved = library.layouts.single { it.id == imported.id }.elements.single()
        assertEquals(0f, saved.opacity, 0f)
        assertEquals(1f, saved.lockedAspect)
        assertEquals(InputAction.Keys(listOf(28)), library.preset(bindings.id).action(saved))
    }

    @Test fun externalRectButtonsOfEqualScaleShareWidthAndTwoToOneAspect() {
        val raw = """{"id":0,"name":"External","elements":[
            {"type":"BUTTON","shape":"RECT","bindings":["KEY_SPACE"],"scale":1.0,"x":0.3,"y":0.3,"text":"Handbrake"},
            {"type":"BUTTON","shape":"ROUND_RECT","bindings":["KEY_C"],"scale":1.0,"x":0.6,"y":0.6,"text":""}
        ]}"""
        val (layout, _) = import(raw)!!
        val (labelled, plain) = layout.elements
        assertEquals(labelled.width, plain.width, .002f)
        assertEquals(labelled.height, plain.height, .002f)
        assertEquals(2f, labelled.width * 1000f / (labelled.height * 500f), .05f)
    }

    @Test fun importsOlderDroidDeckAndWinlatorFiles() {
        val raw = """{"id":0,"name":"DroidDeck","cursorSpeed":1.5,"elements":[
            {"type":"BUTTON","shape":"CIRCLE","bindings":["KEY_SPACE"],"scale":1.2,"x":0.8,"y":0.7,"toggleSwitch":false,"text":"Jump","opacity":0.5},
            {"type":"BUTTON","shape":"ROUND_RECT","bindings":["KEY_CTRL_L","KEY_C"],"scale":1.0,"x":0.3,"y":0.2,"toggleSwitch":true,"text":""},
            {"type":"STICK","shape":"ROUND_RECT","bindings":["KEY_W","","KEY_D","","KEY_S","","KEY_A",""],"scale":1.0,"x":0.2,"y":0.7},
            {"type":"STICK","bindings":["KEY_UP","KEY_RIGHT","KEY_DOWN","KEY_LEFT"],"scale":1.0,"x":0.6,"y":0.5},
            {"type":"D_PAD","bindings":["KEY_I","KEY_L","KEY_K","KEY_J"],"scale":1.0,"x":0.4,"y":0.5},
            {"type":"TRACKPAD","bindings":["MOUSE_MOVE_LEFT"]},
            {"type":"BUTTON","bindings":["GAMEPAD_BUTTON_A"],"x":0.1,"y":0.1}
        ]}"""
        val (layout, actions) = import(raw)!!
        assertEquals("DroidDeck", layout.name)
        assertEquals(listOf(InputElementKind.BUTTON, InputElementKind.BUTTON, InputElementKind.STICK, InputElementKind.STICK, InputElementKind.DPAD), layout.elements.map { it.kind })
        val jump = layout.elements[0]
        assertEquals("Jump", jump.name)
        assertEquals(.5f, jump.opacity, .001f)
        assertEquals(InputButtonShape.CIRCLE, jump.buttonShape)
        assertEquals(.8f, jump.x + jump.width / 2, .001f)
        assertEquals(6f * 10f * 1.2f / 500f, jump.height, .002f)
        assertTrue(layout.elements[1].toggle)
        assertEquals(InputAction.Keys(listOf(29, 46)), actions.action(layout.elements[1]))
        assertEquals(InputAction.Directions(17, 32, 31, 30, listOf(0, 0, 0, 0)), actions.action(layout.elements[2]))
        assertEquals(InputAction.Directions(103, 106, 108, 105, listOf(0, 0, 0, 0)), actions.action(layout.elements[3]))
        assertEquals(InputAction.Directions(23, 38, 37, 36), actions.action(layout.elements[4]))
    }

    @Test fun wideAspectAndEdgePositionAreKept() {
        val raw = """{"elements":[{"type":"BUTTON","shape":"RECT","bindings":["KEY_E"],"scale":1.0,"aspect":12,"x":1.0,"y":0.5}]}"""
        val (layout, _) = import(raw)!!
        val e = layout.elements.single()
        assertEquals(12f, e.width * 1000f / (e.height * 500f), .3f)
        assertEquals(1f, e.x + e.width, .001f)
    }

    @Test fun rejectsFilesWithoutUsableControls() {
        assertNull(import("not json"))
        assertNull(import("""{"name":"x"}"""))
        assertNull(import("""{"elements":[{"type":"BUTTON","bindings":["GAMEPAD_BUTTON_A"]}]}"""))
        val (layout, _) = import("""{"elements":[{"type":"BUTTON","bindings":["KEY_E"],"x":"bad","scale":-1}]}""")!!
        assertEquals("Fallback", layout.name)
        assertEquals(.5f, layout.elements.single().x + layout.elements.single().width / 2, .001f)
    }

    @Test fun layoutsWithoutKeyBindingsHaveNothingToExport() {
        val library = InputLibraries.read(context)
        val gamepad = library.layouts.first { it.id == InputLibraries.OVERLAY }
        assertNull(InputLayoutFile.export(gamepad, library.bindings.firstOrNull { it.layoutId == gamepad.id }, 1000, 500))
        assertEquals("A_B_.icp", InputLayoutFile.fileName(gamepad.copy(name = "A/B?")))
    }
}
