package com.droiddeck.launcher.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.droiddeck.launcher.R
import com.droiddeck.launcher.input.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun BackgroundImageField(styles: List<InputDecoration>, element: InputSurfaceElement?,
    onChange: (String?, (InputDecoration) -> InputDecoration) -> Unit) {
    val images = styles.map { it.backgroundImage }.distinct()
    val crops = styles.map { it.crop }.distinct()
    ButtonImageField(element, true, images.singleOrNull().orEmpty(), crops.first(),
        mixed = images.size > 1 || crops.size > 1) { name, crop ->
        onChange(null) { it.copy(backgroundImage = name, crop = crop ?: InputImageCrop()) }
    }
}

private data class ImageEdit(val name: String, val bitmap: Bitmap, val crop: InputImageCrop, val shape: Path, val imported: Boolean)

@Composable
internal fun ButtonImageField(element: InputSurfaceElement?, background: Boolean, name: String, crop: InputImageCrop?,
    mixed: Boolean = false, onChange: (String, InputImageCrop?) -> Unit) {
    val draft = LocalSurfaceDraft.current
    val target = element ?: draft?.selectedItems?.firstOrNull { it.kind != InputElementKind.TRACKPAD }
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val aspect = config.screenWidthDp.toFloat() / config.screenHeightDp.coerceAtLeast(1)
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(onChange)
    val tag = if (background) "background" else "foreground"
    val direction = if (!background && target?.dpadPiece == true) when (target.control) {
        InputControl.UP -> " ↑"
        InputControl.RIGHT -> " →"
        InputControl.DOWN -> " ↓"
        InputControl.LEFT -> " ←"
        else -> ""
    } else ""
    val title = stringResource(if (background) R.string.editor_background_image else R.string.editor_foreground) + direction
    val bitmap = remember(name) { InputButtonImages.load(context, name) }
    var edit by remember(target?.id) { mutableStateOf<ImageEdit?>(null) }
    fun begin(file: String, image: Bitmap, initial: InputImageCrop?, imported: Boolean = false) {
        val shape = target?.let { draft?.imageWindow?.invoke(it.id, background) } ?: Path().apply {
            val ratio = target?.let { it.width * aspect / it.height } ?: 1f
            val radius = when (target?.buttonShape) {
                InputButtonShape.CIRCLE, InputButtonShape.PILL -> .5f
                InputButtonShape.RECTANGLE -> 0f
                else -> .18f
            }
            addRoundRect(0f, 0f, ratio, 1f, radius, radius, Path.Direction.CW)
        }
        edit = ImageEdit(file, image, initial ?: InputImageCrop(), shape, imported)
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val file = withContext(Dispatchers.IO) { InputButtonImages.import(context.applicationContext, uri) }
            val image = file?.let { InputButtonImages.load(context, it) }
            if (file != null && image != null) begin(file, image, null, imported = true)
            else Toast.makeText(context, R.string.appimg_import_failed, Toast.LENGTH_SHORT).show()
        }
    }
    SettingsRow(title, null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val select = { pick.launch("image/*") }
            val modifier = Modifier.size(44.dp).testTag("input-$tag-image")
            when {
                mixed -> ValueChip(stringResource(R.string.editor_mixed), false, onClick = select)
                bitmap != null -> Image(bitmap.asImageBitmap(), title, modifier.clip(Shape12).clickable(onClick = select),
                    contentScale = ContentScale.Crop)
                else -> HeaderIconButton(title, Icons.Default.Image, "$tag-image", modifier, onClick = select)
            }
            HeaderIconButton(stringResource(R.string.editor_crop), Icons.Default.Crop, "$tag-crop",
                Modifier.size(42.dp).testTag("input-$tag-crop"), enabled = bitmap != null) {
                if (bitmap != null) begin(name, bitmap, crop)
            }
            HeaderIconButton(stringResource(R.string.add_app_clear_icon), Icons.Default.Close, "$tag-reset",
                Modifier.size(42.dp).testTag("input-$tag-reset"), enabled = mixed || name.isNotEmpty()) { current("", null) }
        }
    }
    edit?.let { item ->
        ImageCropDialog(item, title, onCancel = {
            edit = null
            if (item.imported) InputButtonImages.discardImport(context, item.name)
        }) { result ->
            current(item.name, result)
            edit = null
        }
    }
}

@Composable
private fun ImageCropDialog(item: ImageEdit, title: String, onCancel: () -> Unit, onApply: (InputImageCrop) -> Unit) {
    var crop by remember(item) { mutableStateOf(item.crop) }
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize().testTag("input-crop-dialog"), color = MaterialTheme.colorScheme.surface) {
            Row(Modifier.safeDrawingPadding().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CropPreview(item, { crop }, { crop = it }, Modifier.weight(1.45f).fillMaxHeight())
                Column(Modifier.weight(1f).align(Alignment.CenterVertically).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        HeaderIconButton(stringResource(R.string.game_settings_default), Icons.Default.RestartAlt, "crop-reset",
                            Modifier.size(42.dp).testTag("input-crop-reset")) { crop = InputImageCrop() }
                    }
                    Text(stringResource(R.string.editor_crop_hint), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ValueSlider((crop.zoom * 100).roundToInt(), 100..500, 1, true, null,
                        format = { "$it%" }, modifier = Modifier.testTag("input-crop-zoom")) {
                        crop = crop.copy(zoom = it / 100f)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SecondaryButton(stringResource(R.string.common_cancel), compact = true,
                            modifier = Modifier.weight(1f).testTag("input-crop-cancel"), onClick = onCancel)
                        PrimaryButton(stringResource(R.string.common_ok), compact = true, fill = true,
                            modifier = Modifier.weight(1f).testTag("input-crop-apply")) { onApply(crop) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CropPreview(item: ImageEdit, current: () -> InputImageCrop, change: (InputImageCrop) -> Unit, modifier: Modifier) {
    val image = item.bitmap
    val bounds = remember(item) { RectF().also { item.shape.computeBounds(it, false) } }
    val frame = remember(item) { RectF() }
    val dest = remember(item) { RectF() }
    val mask = remember(item) { Path() }
    val matrix = remember { Matrix() }
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    val accent = MaterialTheme.colorScheme.primary.toArgb()
    val update by rememberUpdatedState(change)
    val value by rememberUpdatedState(current)
    fun scaleToFit(width: Float, height: Float) = .84f * minOf(width / bounds.width(), height / bounds.height())
    Canvas(modifier.clip(Shape12).background(Color.Black).testTag("input-crop-preview").pointerInput(item) {
        detectTransformGestures { _, pan, zoom, _ ->
            val scale = scaleToFit(size.width.toFloat(), size.height.toFloat())
            update(value().moved(pan.x, pan.y, zoom, bounds.width() * scale, bounds.height() * scale, image.width.toFloat() / image.height))
        }
    }) {
        val canvas = drawContext.canvas.nativeCanvas
        val scale = scaleToFit(size.width, size.height)
        matrix.setScale(scale, scale)
        matrix.postTranslate(center.x - bounds.centerX() * scale, center.y - bounds.centerY() * scale)
        matrix.mapRect(frame, bounds)
        item.shape.transform(matrix, mask)
        dest.set(frame)
        dest.cover(image, current())
        paint.style = Paint.Style.FILL
        paint.alpha = 68
        canvas.drawBitmap(image, null, dest, paint)
        val saved = canvas.save()
        canvas.clipPath(mask)
        canvas.drawColor(android.graphics.Color.BLACK)
        paint.alpha = 255
        canvas.drawBitmap(image, null, dest, paint)
        paint.color = 0x66ffffff
        paint.strokeWidth = 1.dp.toPx()
        for (i in 1..2) {
            val x = frame.left + i * frame.width() / 3f
            val y = frame.top + i * frame.height() / 3f
            canvas.drawLine(x, frame.top, x, frame.bottom, paint)
            canvas.drawLine(frame.left, y, frame.right, y, paint)
        }
        canvas.restoreToCount(saved)
        paint.style = Paint.Style.STROKE
        paint.color = accent
        paint.strokeWidth = 2.dp.toPx()
        canvas.drawPath(mask, paint)
    }
}
