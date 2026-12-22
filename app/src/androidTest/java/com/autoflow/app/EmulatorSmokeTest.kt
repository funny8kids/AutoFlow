package com.autoflow.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机/模拟器冒烟：验证冷启动 → 跳过引导 → 首页 → 模板库 → 新建宏编辑器 → 返回首页。
 * 在设备上关闭无限动画，避免 Compose waitForIdle 被持续帧阻塞。
 */
@RunWith(AndroidJUnit4::class)
class EmulatorSmokeTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun disableInfiniteAnimationsForInstrumentation() {
            System.setProperty("autoflow.disableInfiniteAnimations", "true")
        }
    }

    private fun containsText(text: String): Boolean =
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun waitForText(text: String, timeoutMs: Long = 15_000L) {
        compose.waitUntil(timeoutMs) { containsText(text) }
    }

    private fun tapText(text: String) {
        compose.onAllNodesWithText(text).onFirst().performClick()
        compose.waitForIdle()
    }

    private fun scrollToText(text: String) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text))
        compose.waitForIdle()
    }

    @Test
    fun coldStartNavigatesCoreScreens() {
        // 首次安装会进入引导页；已完成后直达首页。
        compose.waitUntil(15_000L) { containsText("跳过") || containsText("快捷操作") }
        if (containsText("跳过")) tapText("跳过")

        waitForText("快捷操作")
        scrollToText("新建自动化宏")
        compose.onNodeWithText("新建自动化宏").assertIsDisplayed()

        // 模板页
        tapText("模板")
        waitForText("模板库")
        compose.onAllNodesWithText("模板库").onFirst().assertIsDisplayed()

        // 返回首页并进入宏编辑器
        tapText("首页")
        waitForText("快捷操作")
        scrollToText("新建自动化宏")
        tapText("新建自动化宏")
        waitForText("编辑宏")
        compose.onAllNodesWithText("编辑宏").onFirst().assertIsDisplayed()

        // 返回宏列表，验证导航栈完整
        compose.onNodeWithContentDescription("返回").performClick()
        compose.waitForIdle()
        waitForText("自动化中心")
    }
}
