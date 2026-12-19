package cn.enaium.lemon.platform

import cn.enaium.compencil.graphics.text.TextEngine

/** Starts the native desktop window host with the already-loaded text engine. */
expect fun runDesktopApp(textEngine: TextEngine?)
