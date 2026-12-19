package cn.enaium.lemon.ui

import cn.enaium.compencil.geometry.Alignment
import cn.enaium.compencil.geometry.Color
import cn.enaium.compencil.geometry.dp
import cn.enaium.compencil.graphics.RectangleShape
import cn.enaium.compencil.material3.HorizontalDivider
import cn.enaium.compencil.material3.MaterialTheme
import cn.enaium.compencil.material3.OutlinedButton
import cn.enaium.compencil.material3.Surface
import cn.enaium.compencil.material3.TextButton
import cn.enaium.compencil.navigation.runtime.NavBackStack
import cn.enaium.compencil.navigation.runtime.NavKey
import cn.enaium.compencil.navigation.runtime.entryProvider
import cn.enaium.compencil.navigation.runtime.rememberNavBackStack
import cn.enaium.compencil.navigation.ui.NavDisplay
import cn.enaium.compencil.runtime.Composable
import cn.enaium.compencil.runtime.mutableStateOf
import cn.enaium.compencil.runtime.remember
import cn.enaium.compencil.ui.Box
import cn.enaium.compencil.ui.Column
import cn.enaium.compencil.ui.HorizontalArrangement
import cn.enaium.compencil.ui.Modifier
import cn.enaium.compencil.ui.Row
import cn.enaium.compencil.ui.SemanticsRole
import cn.enaium.compencil.ui.Spacer
import cn.enaium.compencil.ui.Text
import cn.enaium.compencil.ui.VerticalArrangement
import cn.enaium.compencil.ui.background
import cn.enaium.compencil.ui.fillMaxHeight
import cn.enaium.compencil.ui.fillMaxSize
import cn.enaium.compencil.ui.fillMaxWidth
import cn.enaium.compencil.ui.height
import cn.enaium.compencil.ui.padding
import cn.enaium.compencil.ui.semantics
import cn.enaium.compencil.ui.weight
import cn.enaium.compencil.ui.width
import cn.enaium.lemon.platform.LemonPlatform
import cn.enaium.lemon.platform.currentPlatform
import cn.enaium.lemon.platform.homeDirectory
import cn.enaium.lemon.platform.resizeAppWindow
import cn.enaium.lemon.platform.tempDirectory
import cn.enaium.lemon.util.getValue
import cn.enaium.lemon.util.setValue

const val COMPACT_WINDOW_WIDTH = 383
const val COMPACT_WINDOW_HEIGHT = 618
const val EXPANDED_WINDOW_WIDTH = 1000
const val EXPANDED_WINDOW_HEIGHT = 618

enum class LemonPage(val title: String) {
    Junk("一键清理"),
    BigFiles("大文件清理"),
    Duplicates("重复文件清理"),
    SimilarPhotos("相似照片清理"),
    Privacy("隐私清理"),
    Uninstaller("应用卸载"),
    StartupItems("启动项管理"),
    Disk("磁盘空间分析"),
    System("系统信息"),
    Rules("清理规则"),
}

private sealed interface LemonDestination : NavKey {
    data object ToolGrid : LemonDestination
    data class Tool(val page: LemonPage) : LemonDestination
}

@Composable
fun LemonApp(
    resizeWindow: (Int, Int) -> Boolean = ::resizeAppWindow,
    injectedControllers: AppControllers? = null,
    surfaceColor: Color? = Color.White,
) {
    LemonTheme {
        val defaultControllers = remember(injectedControllers) {
            if (injectedControllers == null) {
                AppControllers(currentPlatform(), homeDirectory(), tempDirectory())
            } else {
                null
            }
        }
        val controllers = injectedControllers ?: defaultControllers!!
        val platform = controllers.platform
        val home = controllers.home
        val temp = controllers.tempDir
        var expanded by remember { mutableStateOf(false) }
        var wideLayout by remember { mutableStateOf(false) }
        val backStack = rememberNavBackStack(LemonDestination.ToolGrid)

        val resetToToolGrid: () -> Unit = {
            while (backStack.size > 1) backStack.removeLastOrNull()
            if (backStack.isEmpty()) {
                backStack.add(LemonDestination.ToolGrid)
            } else {
                backStack[0] = LemonDestination.ToolGrid
            }
        }
        val openPanel: (LemonPage?, Boolean) -> Unit = { tool, autoScan ->
            val resized = resizeWindow(EXPANDED_WINDOW_WIDTH, EXPANDED_WINDOW_HEIGHT)
            wideLayout = resized
            expanded = true
            resetToToolGrid()
            if (tool != null) {
                backStack.add(LemonDestination.Tool(tool))
            }
            if (autoScan && tool == LemonPage.Junk) {
                controllers.junk.scan()
            }
        }
        val collapse: () -> Unit = {
            resizeWindow(COMPACT_WINDOW_WIDTH, COMPACT_WINDOW_HEIGHT)
            expanded = false
            wideLayout = false
            resetToToolGrid()
        }
        val togglePanel: () -> Unit = {
            if (expanded) collapse() else openPanel(null, false)
        }

        val content: @Composable () -> Unit = {
            when {
                !expanded -> Box(modifier = Modifier.fillMaxSize()) {
                    LeftScanPanel(
                        expanded = false,
                        onScan = { openPanel(LemonPage.Junk, true) },
                        onTogglePanel = togglePanel,
                        backgroundStatus = {
                            BackgroundTaskStatus(controllers) { page -> openPanel(page, false) }
                        },
                    )
                }
                wideLayout -> Row(modifier = Modifier.fillMaxSize()) {
                    LeftScanPanel(
                        expanded = true,
                        onScan = { openPanel(LemonPage.Junk, true) },
                        onTogglePanel = togglePanel,
                        backgroundStatus = {
                            BackgroundTaskStatus(controllers) { page -> openPanel(page, false) }
                        },
                    )
                    Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(PanelDivider)) {}
                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        RightPanelContent(
                            backStack = backStack,
                            onCollapse = collapse,
                            platform = platform,
                            home = home,
                            temp = temp,
                            controllers = controllers,
                        )
                    }
                }
                else -> Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.Center,
                        horizontalArrangement = HorizontalArrangement.spacedBy(8.dp),
                    ) {
                        Text("Lemon Cleaner", style = MaterialTheme.typography.titleSmall, color = TitleInk)
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(
                            onClick = collapse,
                            modifier = Modifier.semantics {
                                role = SemanticsRole.Button
                                label = "收起功能面板"
                                onClick = collapse
                            },
                        ) { Text("收起") }
                    }
                    HorizontalDivider(color = PanelDivider)
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        RightPanelContent(
                            backStack = backStack,
                            onCollapse = collapse,
                            platform = platform,
                            home = home,
                            temp = temp,
                            controllers = controllers,
                        )
                    }
                }
            }
        }
        if (surfaceColor != null) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                shape = RectangleShape,
                color = surfaceColor,
            ) { content() }
        } else {
            Box(modifier = Modifier.fillMaxSize()) { content() }
        }
    }
}

@Composable
private fun RightPanelContent(
    backStack: NavBackStack<NavKey>,
    onCollapse: () -> Unit,
    platform: LemonPlatform,
    home: String,
    temp: String,
    controllers: AppControllers,
) {
    val goBack: () -> Unit = {
        if (backStack.size > 1) backStack.removeLastOrNull()
    }
    val provider = entryProvider<NavKey> {
        entry(LemonDestination.ToolGrid) {
            ToolGridPanel(onOpenTool = { page -> backStack.add(LemonDestination.Tool(page)) })
        }
        entry<LemonDestination.Tool> { destination ->
            ToolPagePanel(
                page = destination.page,
                onBack = goBack,
                onCollapse = onCollapse,
                platform = platform,
                home = home,
                temp = temp,
                controllers = controllers,
            )
        }
    }
    NavDisplay(
        backStack = backStack,
        modifier = Modifier.fillMaxSize(),
        onBack = goBack,
        entryProvider = provider,
    )
}

@Composable
private fun ToolPagePanel(
    page: LemonPage,
    onBack: () -> Unit,
    onCollapse: () -> Unit,
    platform: LemonPlatform,
    home: String,
    temp: String,
    controllers: AppControllers,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.Center,
                horizontalArrangement = HorizontalArrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = onBack,
                    modifier = Modifier.semantics {
                        role = SemanticsRole.Button
                        label = "返回工具列表"
                        onClick = onBack
                    },
                ) { Text("‹ 返回工具列表") }
                Spacer(Modifier.weight(1f))
                Text(
                    page.title,
                    style = MaterialTheme.typography.labelLarge,
                    color = SubtleInk,
                )
                TextButton(
                    onClick = onCollapse,
                    modifier = Modifier.semantics {
                        role = SemanticsRole.Button
                        label = "收起功能面板"
                        onClick = onCollapse
                    },
                ) { Text("收起") }
            }
            HorizontalDivider(color = PanelDivider)
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                PageContent(
                    page = page,
                    platform = platform,
                    home = home,
                    temp = temp,
                    controllers = controllers,
                )
            }
        }
    }
}

@Composable
private fun PageContent(
    page: LemonPage,
    platform: LemonPlatform,
    home: String,
    temp: String,
    controllers: AppControllers,
) {
    when (page) {
        LemonPage.Junk -> JunkCleanPage(controllers.engine, controllers.junk)
        LemonPage.BigFiles -> BigFilesPage(platform, home, temp, controllers.bigFiles)
        LemonPage.Duplicates -> DuplicatesPage(home, controllers.duplicates)
        LemonPage.SimilarPhotos -> SimilarPhotosPage(home, controllers.similarPhotos)
        LemonPage.Privacy -> PrivacyPage(platform, home, temp, controllers.privacy)
        LemonPage.Uninstaller -> UninstallerPage(platform, home, controllers.uninstaller)
        LemonPage.StartupItems -> StartupItemsPage(home, controllers.startupItems)
        LemonPage.Disk -> DiskAnalyzerPage(home, controllers.disk)
        LemonPage.System -> SystemInfoPage()
        LemonPage.Rules -> RulesPage()
    }
}
