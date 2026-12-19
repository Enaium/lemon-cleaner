package cn.enaium.lemon.platform

import cn.enaium.compencil.geometry.Color
import cn.enaium.compencil.geometry.Density
import cn.enaium.compencil.geometry.Offset
import cn.enaium.compencil.graphics.text.BitmapTextEngine
import cn.enaium.compencil.graphics.text.TextEngine
import cn.enaium.compencil.renderer.SoftwareRenderer
import cn.enaium.compencil.runtime.CompositionLocalProvider
import cn.enaium.compencil.ui.Key
import cn.enaium.compencil.ui.KeyEvent
import cn.enaium.compencil.ui.LocalTextEngine
import cn.enaium.compencil.ui.PointerButton
import cn.enaium.compencil.ui.PointerEvent
import cn.enaium.compencil.ui.PointerEventType
import cn.enaium.compencil.ui.UiComposition
import cn.enaium.lemon.ui.COMPACT_WINDOW_HEIGHT
import cn.enaium.lemon.ui.COMPACT_WINDOW_WIDTH
import cn.enaium.lemon.ui.LemonApp
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CValuesRef
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.windows.BITMAPINFO
import platform.windows.BITMAPINFOHEADER
import platform.windows.CreateWindowExA
import platform.windows.DefWindowProcA
import platform.windows.DestroyWindow
import platform.windows.DispatchMessageA
import platform.windows.GetClientRect
import platform.windows.GetConsoleWindow
import platform.windows.FreeConsole
import platform.windows.GetDeviceCaps
import platform.windows.SetProcessDPIAware
import platform.windows.GetDC
import platform.windows.GetKeyState
import platform.windows.GetMessageA
import platform.windows.GetModuleHandleA
import platform.windows.HDC
import platform.windows.HINSTANCE
import platform.windows.HMENU
import platform.windows.HWND
import platform.windows.LPARAM
import platform.windows.LRESULT
import platform.windows.MSG
import platform.windows.PAINTSTRUCT
import platform.windows.POINT
import platform.windows.RECT
import platform.windows.ReleaseCapture
import platform.windows.ReleaseDC
import platform.windows.ScreenToClient
import platform.windows.SetCapture
import platform.windows.SetTimer
import platform.windows.KillTimer
import platform.windows.LoadCursorW
import platform.windows.IDC_ARROW
import platform.windows.PostQuitMessage
import platform.windows.ShowWindow
import platform.windows.StretchDIBits
import platform.windows.TranslateMessage
import platform.windows.UINT
import platform.windows.WNDCLASSEXA
import platform.windows.WNDPROC
import platform.windows.WPARAM
import platform.windows.RegisterClassExA
import platform.windows.UnregisterClassA
import platform.windows.AdjustWindowRectEx
import platform.windows.BeginPaint
import platform.windows.FillRect
import platform.windows.GetStockObject
import platform.windows.HBRUSH
import platform.windows.EndPaint
import kotlin.math.roundToInt
import kotlin.time.TimeSource

@OptIn(ExperimentalForeignApi::class)
private class WinHost(private val engine: TextEngine?, private val densityScale: Float) : AutoCloseable {
    val ui = UiComposition()
    private val renderer = SoftwareRenderer(1, 1, Color(0xFFFFFFFFUL))
    private val clock = TimeSource.Monotonic.markNow()
    private var surface = ByteArray(0)
    private var width = 0
    private var height = 0
    private var rasterValid = false
    private var lastMouseX = 0
    private var lastMouseY = 0
    var hwnd: HWND? = null

    init {
        ui.density = Density(densityScale, 1f)
        val activeEngine = engine ?: BitmapTextEngine
        ui.textEngine = activeEngine
        ui.setContent {
            CompositionLocalProvider(LocalTextEngine provides activeEngine) {
                LemonApp(surfaceColor = null)
            }
        }
    }

    fun resizeWindowClient(newWidth: Int, newHeight: Int) {
        if (newWidth <= 0 || newHeight <= 0) return
        if (newWidth == width && newHeight == height) return
        width = newWidth
        height = newHeight
        renderer.resize(width, height)
        surface = ByteArray(width * height * 4)
        rasterValid = false
        ui.requestFrame()
    }

    fun pumpFrame() {
        if (width <= 0 || height <= 0 || hwnd == null) return
        if (!ui.hasFrameWork) return
        ui.sendFrame(clock.elapsedNow().inWholeNanoseconds)
        val displayList = ui.render(width, height)
        renderer.render(displayList)
        val pixels = renderer.pixels
        val target = surface
        var offset = 0
        for (i in pixels.indices) {
            val argb = pixels[i]
            target[offset++] = argb.toByte()
            target[offset++] = (argb ushr 8).toByte()
            target[offset++] = (argb ushr 16).toByte()
            target[offset++] = (argb ushr 24).toByte()
        }
        rasterValid = true
        present()
    }

    private fun blit(dc: HDC?) {
        if (dc == null || !rasterValid || width <= 0 || height <= 0) return
        memScoped {
            val bmi = alloc<BITMAPINFO>()
            bmi.bmiHeader.biSize = sizeOf<BITMAPINFOHEADER>().toUInt()
            bmi.bmiHeader.biWidth = width
            bmi.bmiHeader.biHeight = -height
            bmi.bmiHeader.biPlanes = 1u
            bmi.bmiHeader.biBitCount = 32u
            bmi.bmiHeader.biCompression = 0u
            surface.usePinned { pinned ->
                StretchDIBits(
                    dc,
                    0,
                    0,
                    width,
                    height,
                    0,
                    0,
                    width,
                    height,
                    pinned.addressOf(0),
                    bmi.ptr,
                    0u,
                    0x00CC0020u,
                )
            }
        }
    }

    private fun present() {
        val window = hwnd ?: return
        val dc: HDC = GetDC(window) ?: return
        try {
            blit(dc)
        } finally {
            ReleaseDC(window, dc)
        }
    }

    fun paint(dc: HDC?) {
        if (dc == null) return
        if (rasterValid) {
            blit(dc)
        } else {
            val window = hwnd ?: return
            memScoped {
                val client = alloc<RECT>()
                GetClientRect(window, client.ptr)
                val brush = GetStockObject(0) ?: return
                FillRect(dc, client.ptr, brush.reinterpret())
            }
        }
    }

    fun trackMouse(x: Int, y: Int) {
        lastMouseX = x
        lastMouseY = y
    }

    fun onMouseMove(x: Int, y: Int) {
        lastMouseX = x
        lastMouseY = y
        ui.pointerEvent(PointerEvent(PointerEventType.Move, Offset(x.toFloat(), y.toFloat())))
    }

    fun onMouseButton(down: Boolean, x: Int, y: Int) {
        lastMouseX = x
        lastMouseY = y
        val type = if (down) PointerEventType.Press else PointerEventType.Release
        if (down) {
            hwnd?.let { SetCapture(it) }
        } else {
            ReleaseCapture()
        }
        ui.pointerEvent(PointerEvent(type, Offset(x.toFloat(), y.toFloat()), button = PointerButton.Primary))
    }

    fun onMouseWheel(deltaSteps: Float, x: Int, y: Int) {
        lastMouseX = x
        lastMouseY = y
        ui.pointerEvent(
            PointerEvent(
                PointerEventType.Scroll,
                Offset(x.toFloat(), y.toFloat()),
                scrollDelta = -deltaSteps * 48f * densityScale,
            ),
        )
    }

    fun onKey(virtualKey: Int, pressed: Boolean) {
        val key = when (virtualKey) {
            0x1B -> Key.Escape
            0x09 -> Key.Tab
            0x0D -> Key.Enter
            0x20 -> Key.Space
            0x08 -> Key.Backspace
            0x2E -> Key.Delete
            0x25 -> Key.ArrowLeft
            0x27 -> Key.ArrowRight
            0x26 -> Key.ArrowUp
            0x28 -> Key.ArrowDown
            0x24 -> Key.Home
            0x23 -> Key.End
            0x41 -> Key.A
            else -> Key.Unknown
        }
        if (key == Key.Unknown) return
        val shift = (GetKeyState(0x10).toInt() and 0x8000) != 0
        val ctrl = (GetKeyState(0x11).toInt() and 0x8000) != 0
        val alt = (GetKeyState(0x12).toInt() and 0x8000) != 0
        ui.keyEvent(
            KeyEvent(
                key = key,
                isPressed = pressed,
                isShiftPressed = shift,
                isCtrlPressed = ctrl,
                isAltPressed = alt,
            ),
        )
    }

    fun onChar(code: Int) {
        if (code < 0x20 || code == 0x7F) return
        val text = code.toChar().toString()
        ui.textInput(text)
    }

    override fun close() {
        hwnd?.let { KillTimer(it, 1u) }
        ui.close()
    }
}

private var activeHost: WinHost? = null

@OptIn(ExperimentalForeignApi::class)
private fun lowWord(value: Long): Int = (value and 0xFFFFL).toInt().toShort().toInt()

@OptIn(ExperimentalForeignApi::class)
private fun highWord(value: Long): Int = ((value ushr 16) and 0xFFFFL).toInt().toShort().toInt()

@OptIn(ExperimentalForeignApi::class)
private fun windowProc(hwnd: HWND?, msg: UINT, wParam: WPARAM, lParam: LPARAM): LRESULT {
    val host = activeHost ?: return DefWindowProcA(hwnd, msg, wParam, lParam)
    val message = msg.toInt()
    val wp = wParam.toLong()
    val lp = lParam.toLong()
    return when (message) {
        0x0005 -> { // WM_SIZE
            val w = (lp and 0xFFFFL).toInt()
            val h = ((lp ushr 16) and 0xFFFFL).toInt()
            host.resizeWindowClient(w, h)
            0
        }
        0x000F -> { // WM_PAINT
            memScoped {
                val ps = alloc<PAINTSTRUCT>()
                val dc = BeginPaint(hwnd, ps.ptr)
                host.paint(dc)
                EndPaint(hwnd, ps.ptr)
            }
            0
        }
        0x0014 -> 1 // WM_ERASEBKGND
        0x0200 -> { // WM_MOUSEMOVE
            val x = lowWord(lp)
            val y = highWord(lp)
            // Hover is visual only; avoid forcing a full software redraw on every
            // cursor move while still forwarding drag events.
            if ((wp.toInt() and 0x0001) != 0) {
                host.onMouseMove(x, y)
            } else {
                host.trackMouse(x, y)
            }
            0
        }
        0x0201 -> { // WM_LBUTTONDOWN
            host.onMouseButton(true, lowWord(lp), highWord(lp))
            0
        }
        0x0202 -> { // WM_LBUTTONUP
            host.onMouseButton(false, lowWord(lp), highWord(lp))
            0
        }
        0x020A -> { // WM_MOUSEWHEEL
            val steps = highWord(wp) / 120f
            val screenX = lowWord(lp)
            val screenY = highWord(lp)
            memScoped {
                val point = alloc<POINT>()
                point.x = screenX
                point.y = screenY
                ScreenToClient(hwnd, point.ptr)
                host.onMouseWheel(steps, point.x, point.y)
            }
            0
        }
        0x0100 -> { // WM_KEYDOWN
            host.onKey(wp.toInt(), true)
            0
        }
        0x0101 -> { // WM_KEYUP
            host.onKey(wp.toInt(), false)
            0
        }
        0x0102 -> { // WM_CHAR
            host.onChar(wp.toInt())
            0
        }
        0x0113 -> { // WM_TIMER
            host.pumpFrame()
            0
        }
        0x0010 -> { // WM_CLOSE
            DestroyWindow(hwnd)
            0
        }
        0x0002 -> { // WM_DESTROY
            PostQuitMessage(0)
            0
        }
        else -> DefWindowProcA(hwnd, msg, wParam, lParam)
    }
}

@OptIn(ExperimentalForeignApi::class)
private val windowProcPointer: WNDPROC = staticCFunction(::windowProc)

@OptIn(ExperimentalForeignApi::class)
actual fun runDesktopApp(textEngine: TextEngine?) {
    // Detach from any parent console and hide the console window, as a fallback
    // for builds launched with a console subsystem.
    FreeConsole()
    GetConsoleWindow()?.let { ShowWindow(it, 0) }
    SetProcessDPIAware()
    val densityScale = memScoped {
        val dc = GetDC(null)
        val dpi = if (dc != null) GetDeviceCaps(dc, 88).coerceAtLeast(96) else 96
        if (dc != null) ReleaseDC(null, dc)
        dpi / 96f
    }
    val host = WinHost(textEngine, densityScale)
    activeHost = host
    val className = "LemonCleanerWindow"
    try {
        memScoped {
            val hInstance: HINSTANCE? = GetModuleHandleA(null)
            val wc = alloc<WNDCLASSEXA>()
            wc.cbSize = sizeOf<WNDCLASSEXA>().toUInt()
            wc.style = 0x0002u or 0x0001u // CS_HREDRAW | CS_VREDRAW
            wc.lpfnWndProc = windowProcPointer
            wc.hInstance = hInstance
            wc.lpszClassName = className.cstr.ptr
            wc.hCursor = LoadCursorW(null, IDC_ARROW)
            if (RegisterClassExA(wc.ptr).toInt() == 0) {
                error("RegisterClassExA failed")
            }
            val style = 0x00CF0000u // WS_OVERLAPPEDWINDOW
            val rect = alloc<RECT>()
            rect.left = 0
            rect.top = 0
            rect.right = (COMPACT_WINDOW_WIDTH * densityScale).roundToInt()
            rect.bottom = (COMPACT_WINDOW_HEIGHT * densityScale).roundToInt()
            AdjustWindowRectEx(rect.ptr, style, 0, 0u)
            val outerWidth = rect.right - rect.left
            val outerHeight = rect.bottom - rect.top
            val window = CreateWindowExA(
                dwExStyle = 0u,
                lpClassName = className,
                lpWindowName = "Lemon Cleaner",
                dwStyle = style,
                X = 120,
                Y = 60,
                nWidth = outerWidth,
                nHeight = outerHeight,
                hWndParent = null,
                hMenu = null,
                hInstance = hInstance,
                lpParam = null,
            ) ?: error("CreateWindowExA failed")
            host.hwnd = window
            ShowWindow(window, 5)
            val client = alloc<RECT>()
            if (GetClientRect(window, client.ptr) != 0) {
                host.resizeWindowClient(client.right - client.left, client.bottom - client.top)
            }
            SetTimer(window, 1u, 16u, null)
            host.pumpFrame()
            val msg = alloc<MSG>()
            while (true) {
                val result = GetMessageA(msg.ptr, null, 0u, 0u)
                if (result <= 0) break
                TranslateMessage(msg.ptr)
                DispatchMessageA(msg.ptr)
            }
            KillTimer(window, 1u)
            UnregisterClassA(className, hInstance)
        }
    } finally {
        host.close()
        activeHost = null
    }
}
