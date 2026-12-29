package de.techkev.kept.watch.tile

import android.content.ComponentName
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.ResourceBuilders.AndroidImageResourceByResId
import androidx.wear.protolayout.ResourceBuilders.ImageResource
import androidx.wear.protolayout.ResourceBuilders.Resources
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.protolayout.material3.ButtonColors
import androidx.wear.protolayout.material3.ColorScheme
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.buttonGroup
import androidx.wear.protolayout.material3.icon
import androidx.wear.protolayout.material3.iconButton
import androidx.wear.protolayout.material3.materialScope
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.modifiers.LayoutModifier
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.protolayout.modifiers.contentDescription
import androidx.wear.protolayout.types.argb
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders.Tile
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.ListenableFuture
import de.techkev.kept.watch.MainActivity
import de.techkev.kept.watch.R
import de.techkev.kept.watch.ui.Capture

/**
 * Kachel neben dem Zifferblatt: mit einem Tipp diktieren oder schreiben.
 *
 * Die Symbole meldet der Dienst selbst an. Material3TileService würde das
 * übernehmen, zeigt sie auf Wear OS 5 und älter aber nicht an.
 */
class CaptureTileService : TileService() {

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest): ListenableFuture<Tile> = ready(
        Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setTileTimeline(
                Timeline.fromLayoutElement(
                    materialScope(this, requestParams.deviceConfiguration, allowDynamicTheme = false, defaultColorScheme = COLORS) { layout() }
                )
            )
            .build()
    )

    override fun onTileResourcesRequest(requestParams: RequestBuilders.ResourcesRequest): ListenableFuture<Resources> = ready(
        Resources.Builder().setVersion(RESOURCES_VERSION).apply {
            for ((id, drawable) in ICONS) addIdToImageMapping(
                id, ImageResource.Builder()
                    .setAndroidResourceByResId(AndroidImageResourceByResId.Builder().setResourceId(drawable).build()).build()
            )
        }.build()
    )

    private fun MaterialScope.layout(): LayoutElement = primaryLayout(
        titleSlot = { text(getString(R.string.tile_label).layoutString) },
        mainSlot = {
            buttonGroup {
                buttonGroupItem {
                    captureButton(Capture.VOICE, R.string.action_dictate, ButtonColors(colorScheme.primary, colorScheme.onPrimary))
                }
                buttonGroupItem {
                    captureButton(Capture.TEXT, R.string.action_type, ButtonColors(colorScheme.secondaryContainer, colorScheme.onSecondaryContainer))
                }
            }
        }
    )

    @Suppress("DEPRECATION") // icon() mit fester id, siehe oben
    private fun MaterialScope.captureButton(capture: Capture, label: Int, colors: ButtonColors) = iconButton(
        onClick = clickable(
            id = capture.name,
            action = ActionBuilders.launchAction(
                ComponentName(this@CaptureTileService, MainActivity::class.java),
                mapOf(MainActivity.EXTRA_CAPTURE to ActionBuilders.stringExtra(capture.name))
            )
        ),
        width = expand(),
        height = expand(),
        modifier = LayoutModifier.contentDescription(getString(label)),
        colors = colors,
        iconContent = { icon(capture.name) }
    )

    private fun <T : Any> ready(value: T): ListenableFuture<T> =
        CallbackToFutureAdapter.getFuture { completer -> completer.set(value) }

    companion object {
        /** Bei anderen Symbolen erhöhen, sonst zeigt die Uhr die alten aus dem Cache. */
        private const val RESOURCES_VERSION = "1"

        private val ICONS = mapOf(Capture.VOICE.name to R.drawable.ic_mic, Capture.TEXT.name to R.drawable.ic_keyboard)

        private val COLORS = ColorScheme(
            primary = 0xFFFBBC04.toInt().argb,
            onPrimary = 0xFF202124.toInt().argb,
            secondaryContainer = 0xFF41331C.toInt().argb,
            onSecondaryContainer = 0xFFFEEFC3.toInt().argb
        )
    }
}
