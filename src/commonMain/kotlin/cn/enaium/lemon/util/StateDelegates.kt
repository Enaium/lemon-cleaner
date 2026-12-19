package cn.enaium.lemon.util

import cn.enaium.compencil.runtime.MutableState
import cn.enaium.compencil.runtime.State
import kotlin.reflect.KProperty

operator fun <T> State<T>.getValue(thisRef: Any?, property: KProperty<*>): T = value

operator fun <T> MutableState<T>.setValue(thisRef: Any?, property: KProperty<*>, newValue: T) {
    value = newValue
}
