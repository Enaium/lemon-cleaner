package cn.enaium.lemon.platform

import cn.enaium.compencil.graphics.text.BitmapTextEngine
import cn.enaium.compencil.graphics.text.TextEngine
import cn.enaium.compencil.platform.WindowConfig
import cn.enaium.compencil.platform.sdl.SdlApplication
import cn.enaium.compencil.runtime.CompositionLocalProvider
import cn.enaium.compencil.ui.LocalTextEngine
import cn.enaium.lemon.ui.COMPACT_WINDOW_HEIGHT
import cn.enaium.lemon.ui.COMPACT_WINDOW_WIDTH
import cn.enaium.lemon.ui.LemonApp

actual fun runDesktopApp(textEngine: TextEngine?) {
    SdlApplication().run(WindowConfig("Lemon Cleaner", COMPACT_WINDOW_WIDTH, COMPACT_WINDOW_HEIGHT)) {
        CompositionLocalProvider(LocalTextEngine provides (textEngine ?: BitmapTextEngine)) {
            LemonApp()
        }
    }
}
