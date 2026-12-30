package org.lizardapps.mqtt.core

import org.lizardapps.mqtt.Problem

/** The texts for the user, apart from Android so that the connection can be tried without it. */
fun interface Texts {
    fun get(id: Int, args: Array<out Any>): String
}

operator fun Texts.invoke(id: Int, vararg args: Any): String = get(id, args)
fun Texts.problem(id: Int, vararg args: Any) = Problem(get(id, args))
