package me.rerere.rikkahub.memlab

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.ui.components.richtext.HighlightCodeBlock
import me.rerere.rikkahub.ui.context.LocalSettings

private const val TAG = "MemLab"

/**
 * Debug-only measurement scene: one chat message holding several heavy inline previews.
 *
 * The activity renders the production `HighlightCodeBlock` (SVG / HTML / Mermaid previews) inside
 * the same LazyColumn shape the chat list uses, so the WebView, the inline preview visibility
 * policy and the Android 12 software layer are all the shipped ones. Only the surrounding chat
 * chrome is missing.
 *
 * Extras:
 *  - `scene`: `mixed` (default) or `empty` (baseline without previews)
 *  - `target`: fraction of the scrollable range to settle at, 0..1
 *  - `churn`: scroll through the whole message and back to the top before settling
 */
class MemLabActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scene = intent.getStringExtra("scene") ?: "mixed"
        val target = intent.getFloatExtra("target", 0f)
        val churn = intent.getBooleanExtra("churn", false)
        setContent {
            CompositionLocalProvider(LocalSettings provides Settings()) {
                MaterialTheme {
                    Surface(Modifier.fillMaxSize()) {
                        LabScene(scene = scene, target = target, churn = churn)
                    }
                }
            }
        }
    }
}

@Composable
private fun LabScene(scene: String, target: Float, churn: Boolean) {
    val listState = rememberLazyListState()
    val offsets = remember { mutableMapOf<String, Float>() }
    var itemHeight by remember { mutableStateOf(0) }
    var viewport by remember { mutableStateOf(0) }
    val density = LocalDensity.current.density

    fun pxOf(fraction: Float): Int {
        val range = (itemHeight - viewport).coerceAtLeast(0)
        return (fraction * range).toInt()
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().onSizeChanged { viewport = it.height },
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .onGloballyPositioned {
                        itemHeight = it.size.height
                        offsets["item"] = it.positionInParent().y
                    },
            ) {
                Text(
                    text = "MemLab scene=$scene",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
                when (scene) {
                    "empty" -> Unit
                    "svg" -> SceneBlock("svg", offsets, density) {
                        HighlightCodeBlock(code = Scenes.svg(), language = "svg", completeCodeBlock = true)
                    }
                    "svg-light" -> SceneBlock("svg", offsets, density) {
                        HighlightCodeBlock(code = Scenes.svgLight(), language = "svg", completeCodeBlock = true)
                    }
                    "svg-short" -> SceneBlock("svg", offsets, density) {
                        HighlightCodeBlock(code = Scenes.svgShort(), language = "svg", completeCodeBlock = true)
                    }
                    "short" -> {
                        SceneBlock("svg", offsets, density) {
                            HighlightCodeBlock(code = Scenes.svgShort(), language = "svg", completeCodeBlock = true)
                        }
                        SceneBlock("html", offsets, density) {
                            HighlightCodeBlock(code = Scenes.htmlShort(), language = "html", completeCodeBlock = true)
                        }
                        SceneBlock("mermaid", offsets, density) {
                            HighlightCodeBlock(code = Scenes.mermaid(), language = "mermaid", completeCodeBlock = true)
                        }
                    }
                    "html" -> SceneBlock("html", offsets, density) {
                        HighlightCodeBlock(code = Scenes.html(), language = "html", completeCodeBlock = true)
                    }
                    "mermaid" -> SceneBlock("mermaid", offsets, density) {
                        HighlightCodeBlock(code = Scenes.mermaid(), language = "mermaid", completeCodeBlock = true)
                    }
                    else -> {
                        SceneBlock("svg", offsets, density) {
                            HighlightCodeBlock(code = Scenes.svg(), language = "svg", completeCodeBlock = true)
                        }
                        SceneBlock("html", offsets, density) {
                            HighlightCodeBlock(code = Scenes.html(), language = "html", completeCodeBlock = true)
                        }
                        SceneBlock("mermaid", offsets, density) {
                            HighlightCodeBlock(code = Scenes.mermaid(), language = "mermaid", completeCodeBlock = true)
                        }
                    }
                }
                if (scene == "empty") {
                    repeat(40) { index ->
                        Text(
                            text = "Filler paragraph $index with a few words of body text.",
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        delay(if (scene == "empty") 2_000 else 9_000)
        Log.i(
            TAG,
            "READY scene=$scene item=${itemHeight}px viewport=${viewport}px " +
                "density=$density offsets=${offsets.entries.joinToString { "${it.key}@${it.value}" }}",
        )
        if (churn) {
            for (fraction in listOf(0f, 0.35f, 0.7f, 1f, 0.5f, 0f)) {
                listState.scrollToItem(0, pxOf(fraction))
                Log.i(TAG, "CHURN px=${pxOf(fraction)}")
                delay(1_500)
            }
            delay(3_000)
            Log.i(TAG, "SETTLED px=0 churn=true")
        } else {
            listState.scrollToItem(0, pxOf(target))
            Log.i(TAG, "SETTLED px=${pxOf(target)} target=$target")
        }
    }
}

@Composable
private fun SceneBlock(
    name: String,
    offsets: MutableMap<String, Float>,
    density: Float,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .onGloballyPositioned { offsets[name] = it.positionInParent().y / density },
    ) {
        content()
    }
}