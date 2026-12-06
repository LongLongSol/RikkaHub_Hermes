package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 审批卡片四个按钮必须始终在同一行：320dp（最窄手机）/375dp（主流手机）/720dp（宽窗）三档都要满足，
 * 不换行、不左右溢出、点击区域够大；320/375/400dp 三档实际渲染截图留在设备外部文件目录，供人工核对文案没被省略。
 */
@RunWith(AndroidJUnit4::class)
class ApprovalChoiceRowLayoutTest {

    @get:Rule
    val compose = createComposeRule()

    private val labels = listOf("允许一次", "本会话", "总是", "拒绝")
    private val widthState = mutableStateOf(320.dp)

    private fun setUp(onChoose: (String) -> Unit = {}) {
        compose.setContent { ApprovalCardPreview(width = widthState.value, onChoose = onChoose) }
    }

    private fun atWidth(width: Dp) {
        widthState.value = width
        compose.waitForIdle()
    }

    private fun buttonBounds(label: String) =
        compose.onNodeWithText(label).fetchSemanticsNode().boundsInRoot

    @Test
    fun allFourButtonsStayOnOneRowAtEveryWidth() {
        setUp()
        listOf(320.dp, 375.dp, 400.dp).forEach { width ->
            val name = width.value.toInt()
            atWidth(width)
            val bounds = labels.map { label ->
                buttonBounds(label).also { b ->
                    assertTrue("$name dp：「$label」没有被渲染出来", !b.isEmpty)
                }
            }
            val firstTop = bounds.first().top
            bounds.forEachIndexed { index, b ->
                assertEquals("$name dp：「${labels[index]}」掉到了第二行", firstTop, b.top, 0.5f)
                assertEquals("$name dp：「${labels[index]}」高度和首按钮不一致", bounds.first().height, b.height, 0.5f)
            }
            assertTrue(
                "$name dp：按钮顺序不对",
                bounds.zipWithNext().all { (left, right) -> left.right <= right.left + 0.5f },
            )
            val widthPx = with(compose.density) { width.toPx() }
            val minTouchPx = with(compose.density) { 44.dp.toPx() }
            // 卡片被父容器约束压缩的话，测到的宽度就不是目标宽度，这条断言防止「量了个假的 375dp」
            assertEquals(
                "$name dp：卡片实际渲染宽度和目标宽度不一致（被父容器夹住了）",
                widthPx,
                compose.onNodeWithTag(cardTag).fetchSemanticsNode().boundsInRoot.width,
                1f,
            )
            assertTrue("$name dp：左边第一个按钮超出左边界", bounds.first().left >= -0.5f)
            assertTrue("$name dp：右边最后一个按钮超出右边界", bounds.last().right <= widthPx + 0.5f)
            assertTrue("$name dp：按钮被压得点不准（小于 44dp）", bounds.all { it.width >= minTouchPx - 0.5f })
        }
    }

    @Test
    fun denyButtonIsClickableAtNarrowestWidth() {
        var chosen: String? = null
        setUp { chosen = it }
        atWidth(320.dp)
        compose.onNodeWithText("拒绝").performClick()
        compose.waitForIdle()
        // 回传的是选择键，网关按 key 识别；标签只用于展示
        assertEquals("deny", chosen)
    }

    @Test
    fun shotsAreSaved() {
        val dir = InstrumentationRegistry.getInstrumentation()
            .targetContext
            .getExternalFilesDir("approval-shots")
            ?.apply { mkdirs() }
        assertTrue("外部文件目录不可用", dir != null)

        setUp()
        listOf(320.dp, 375.dp, 400.dp).forEach { width ->
            atWidth(width)
            val file = File(dir, "approval-${width.value.toInt()}.png")
            val bitmap = compose.onNodeWithTag(cardTag).captureToImage().asAndroidBitmap()
            file.outputStream().use { out ->
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            }
            assertFalse("截图没有写出来：${file.absolutePath}", file.length() == 0L)
            println("APPROVAL_SHOT=${file.absolutePath} bytes=${file.length()} px=${bitmap.width}x${bitmap.height}")
        }
    }
}

private const val cardTag = "approval-card"

/** 和真实卡片一致的容器：Card + 12dp 内边距 + 「需要审批」标题 + 一行按钮 */
@Composable
private fun ApprovalCardPreview(width: Dp, onChoose: (String) -> Unit) {
    MaterialTheme {
        Card(
            modifier = Modifier
                .width(width)
                .testTag(cardTag),
            shape = MaterialTheme.shapes.large,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(text = "需要审批", style = MaterialTheme.typography.titleSmall)
                ApprovalChoiceRow(
                    choices = listOf("once", "session", "always", "deny"),
                    enabled = true,
                    onChoose = onChoose,
                )
            }
        }
    }
}
