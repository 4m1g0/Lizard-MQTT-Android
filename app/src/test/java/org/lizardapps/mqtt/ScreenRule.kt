package org.lizardapps.mqtt

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.rules.ActivityScenarioRule
import org.junit.Rule
import org.junit.runner.RunWith
import org.lizardapps.mqtt.ui.Colors
import org.lizardapps.mqtt.ui.LocalUi
import org.lizardapps.mqtt.ui.UiState
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Base of the tests of screens: they run on the PC, and `picture("name")` leaves a PNG in app/build/pictures. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xhdpi", application = android.app.Application::class)
abstract class ScreenTest {
    @get:Rule val compose: AndroidComposeTestRule<ActivityScenarioRule<ComponentActivity>, ComponentActivity> = createAndroidComposeRule<ComponentActivity>()
    val hub = FakeHub()
    val ui = UiState().apply { profileId = "p1" }

    fun show(content: @Composable () -> Unit) = compose.setContent {
        MaterialTheme(Colors) {
            CompositionLocalProvider(LocalHub provides hub, LocalUi provides ui, LocalContentColor provides Colors.onSurface) {
                Box(Modifier.fillMaxSize().background(Colors.surface)) { content() }
            }
        }
    }

    fun picture(name: String) {
        compose.waitForIdle()
        val file = File("build/pictures/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
