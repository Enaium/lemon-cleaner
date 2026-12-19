package cn.enaium.lemon

import cn.enaium.lemon.platform.loadPlatformTextEngine
import cn.enaium.lemon.platform.runDesktopApp

fun main() {
    loadPlatformTextEngine().use { engine ->
        runDesktopApp(engine)
    }
}
