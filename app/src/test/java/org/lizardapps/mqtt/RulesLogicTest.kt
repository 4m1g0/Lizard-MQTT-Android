package org.lizardapps.mqtt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.lizardapps.mqtt.ui.RuleProblem
import org.lizardapps.mqtt.ui.addNested
import org.lizardapps.mqtt.ui.matchingRule
import org.lizardapps.mqtt.ui.matchingTopics
import org.lizardapps.mqtt.ui.newRule
import org.lizardapps.mqtt.ui.saveProblem
import org.lizardapps.mqtt.ui.step
import org.lizardapps.mqtt.ui.stepProblems
import org.lizardapps.mqtt.ui.withNested
import org.lizardapps.mqtt.ui.withRule

class RulesLogicTest {
    @Test fun theFirstEnabledRuleOfTheConnection() {
        val rules = listOf(newRule("a/#").copy(enabled = false), newRule("a/+").copy(connectionId = "other"), newRule("a/b"), newRule("#"))
        assertSame(rules[2], matchingRule(rules, "c1", "a/b"))
    }

    @Test fun nestedStepsGoInsideTheOneThatProducesTheField() {
        val once = newRule("t").withNested("list[3].data")
        assertEquals(listOf("list[*].data"), once.nested.map { it.path })
        assertSame(once.nested, addNested(once.nested, "list[0].data"))
        assertEquals(listOf("list[*].data.inner"), once.withNested("list[1].data.inner").nested[0].nested.map { it.path })
        val deeper = once.withNested("list[1].data[0].deep").withNested("list[2].data[5].deep.more")
        assertEquals("list[*].data[*].deep", deeper.nested[0].nested[0].path)
        assertEquals("list[*].data[*].deep.more", deeper.nested[0].nested[0].nested[0].path)
        val concrete = once.copy(nested = listOf(once.nested[0].copy(path = "list[0].data")))
        assertEquals(listOf("list[*].data.x"), concrete.withNested("list[0].data.x").nested[0].nested.map { it.path })
        assertEquals(2, once.withNested("list[0].database").nested.size)
    }

    @Test fun whatPreventsSavingAndWhatOnlyWarns() {
        assertEquals(R.string.rules_bad_filter, saveProblem(newRule("a/#/b"))?.text)
        val missing = newRule("a").copy(decoder = Decoder("kaitai", "gone"))
        assertNull(saveProblem(missing))
        assertEquals(listOf(RuleProblem(R.string.rules_schema_removed)), stepProblems(missing.step, emptyList(), emptyMap()))
        assertNotNull(saveProblem(newRule("a").copy(decoder = Decoder("protobuf", "s1", ""))))
        assertNotNull(saveProblem(newRule("a").copy(nested = listOf(Nested("")))))
        val broken = listOf(Schema("s", Schema.PROTOBUF, "x", "x.proto", emptyList()))
        assertEquals(
            listOf("x", "bad"),
            stepProblems(Step(decoder = Decoder("protobuf", "s", "T")), broken, mapOf("s" to SchemaInfo("s", false, "bad")))[0].args,
        )
    }

    @Test fun whereANewRuleGoes() {
        val general = newRule("#")
        val exact = newRule("a/b")
        val wide = newRule("a/+")
        assertEquals(listOf(exact, general), withRule(listOf(general), exact))
        assertEquals(listOf(general, wide), withRule(listOf(general), wide))
        assertEquals(listOf(general.copy(name = "n"), exact), withRule(listOf(general, exact), general.copy(name = "n")))
    }

    @Test fun topicsSeenThatMatch() {
        val hub = Session()
        hub.add(listOf("a/b", "a/c", "a/b", "d").mapIndexed { i, t -> Message(i + 1L, t, 0, false, 0, false, false, ByteArray(0)) }, 10, 100)
        assertEquals(2, matchingTopics(listOf(hub, hub), "a/+")); assertEquals(3, matchingTopics(listOf(hub), "#")); assertEquals(0, matchingTopics(listOf(hub), "a/#/b"))
    }
}
