package com.autoflow.app

import com.autoflow.app.core.Registry
import com.autoflow.app.core.Templates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 内置模板必须全部引用真实能力，且参数键与注册表严格一致（防止模板静默失效）。 */
class TemplatesSanityTest {

    @Test
    fun templateIdsAndNamesAreUnique() {
        val ids = Templates.all.map { it.id }
        val names = Templates.all.map { it.name }
        assertEquals("模板 id 重复", ids.size, ids.toSet().size)
        assertEquals("模板名称重复", names.size, names.toSet().size)
        assertTrue("模板数量应保持精简", Templates.all.size in 5..12)
    }

    @Test
    fun everyTemplateUsesValidTriggerActionAndParams() {
        Templates.all.forEach { info ->
            val macro = info.build()
            assertTrue("模板 ${info.id} 没有触发器", macro.triggers.isNotEmpty())
            assertTrue("模板 ${info.id} 没有动作", macro.actions.isNotEmpty())

            macro.triggers.forEach { trigger ->
                val spec = Registry.trigger(trigger.type)
                assertNotNull("模板 ${info.id} 使用了不存在的触发器 ${trigger.type}", spec)
                trigger.params.keys.forEach { key ->
                    assertTrue(
                        "模板 ${info.id} 触发器 ${trigger.type} 参数 $key 不存在",
                        spec!!.params.any { it.key == key },
                    )
                }
            }
            macro.actions.forEach { action ->
                val spec = Registry.action(action.type)
                assertNotNull("模板 ${info.id} 使用了不存在的动作 ${action.type}", spec)
                action.params.keys.forEach { key ->
                    assertTrue(
                        "模板 ${info.id} 动作 ${action.type} 参数 $key 不存在",
                        spec!!.params.any { it.key == key },
                    )
                }
            }
            macro.constraints.forEach { constraint ->
                val spec = Registry.constraint(constraint.type)
                assertNotNull("模板 ${info.id} 使用了不存在的约束 ${constraint.type}", spec)
                constraint.params.keys.forEach { key ->
                    assertTrue(
                        "模板 ${info.id} 约束 ${constraint.type} 参数 $key 不存在",
                        spec!!.params.any { it.key == key },
                    )
                }
            }
        }
    }
}
