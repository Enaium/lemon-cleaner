package cn.enaium.lemon.ui

import cn.enaium.compencil.foundation.rememberScrollState
import cn.enaium.compencil.foundation.verticalScroll
import cn.enaium.compencil.geometry.Alignment
import cn.enaium.compencil.geometry.Color
import cn.enaium.compencil.geometry.dp
import cn.enaium.compencil.graphics.RoundedCornerShape
import cn.enaium.compencil.graphics.text.FontWeight
import cn.enaium.compencil.graphics.text.TextAlign
import cn.enaium.compencil.graphics.text.TextStyle
import cn.enaium.compencil.graphics.text.sp
import cn.enaium.compencil.material3.HorizontalDivider
import cn.enaium.compencil.material3.MaterialTheme
import cn.enaium.compencil.runtime.Composable
import cn.enaium.compencil.ui.Box
import cn.enaium.compencil.ui.Column
import cn.enaium.compencil.ui.HorizontalArrangement
import cn.enaium.compencil.ui.Modifier
import cn.enaium.compencil.ui.Row
import cn.enaium.compencil.ui.SemanticsRole
import cn.enaium.compencil.ui.Spacer
import cn.enaium.compencil.ui.Text
import cn.enaium.compencil.ui.VerticalArrangement
import cn.enaium.compencil.ui.align
import cn.enaium.compencil.ui.background
import cn.enaium.compencil.ui.clickable
import cn.enaium.compencil.ui.clip
import cn.enaium.compencil.ui.fillMaxHeight
import cn.enaium.compencil.ui.fillMaxSize
import cn.enaium.compencil.ui.fillMaxWidth
import cn.enaium.compencil.ui.height
import cn.enaium.compencil.ui.padding
import cn.enaium.compencil.ui.semantics
import cn.enaium.compencil.ui.size
import cn.enaium.compencil.ui.weight
import cn.enaium.compencil.ui.width
import cn.enaium.lemon.ui.compencil.DeleteBinLine
import cn.enaium.lemon.ui.compencil.FileCopyLine
import cn.enaium.lemon.ui.compencil.FileListLine
import cn.enaium.lemon.ui.compencil.FileSearchLine
import cn.enaium.lemon.ui.compencil.InformationLine
import cn.enaium.lemon.ui.compencil.GalleryLine
import cn.enaium.lemon.ui.compencil.LoginBoxLine
import cn.enaium.lemon.ui.compencil.MagicLine
import cn.enaium.lemon.ui.compencil.PieChartLine
import cn.enaium.lemon.ui.compencil.ShieldKeyholeLine
import cn.enaium.lemon.ui.compencil.SidebarFoldLine
import cn.enaium.lemon.ui.compencil.SidebarUnfoldLine
import cn.enaium.lemon.ui.compencil.SparklingLine

val LemonGreen = Color.parse("#2ECC9E")
val TitleInk = Color.parse("#1F2329")
val SubtleInk = Color.parse("#94979B")
val ToolTitleInk = Color.parse("#3F3F3F")
val ToolIconInk = Color.parse("#8A8A8A")
val LemonGold = Color.parse("#F6BC2A")
val PanelDivider = Color.parse("#EFEFEF")

@Composable
fun LeftScanPanel(
    expanded: Boolean,
    onScan: () -> Unit,
    onTogglePanel: () -> Unit,
    backgroundStatus: @Composable () -> Unit = {},
) {
    Box(modifier = Modifier.width(COMPACT_WINDOW_WIDTH.dp).fillMaxHeight()) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.Center,
            verticalArrangement = VerticalArrangement.spacedBy(0.dp),
        ) {
            Spacer(Modifier.height(57.dp))
            LemonLogo(modifier = Modifier.size(260.dp))
            Spacer(Modifier.height(41.dp))
            Text(
                "畅快清理，清爽一下",
                modifier = Modifier.fillMaxWidth(),
                style = TextStyle(
                    fontSize = 32.sp,
                    fontWeight = FontWeight.Medium,
                    lineHeight = 39.sp,
                    textAlign = TextAlign.Center,
                ),
                color = TitleInk,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "欢迎使用 Lemon Cleaner",
                modifier = Modifier.fillMaxWidth(),
                style = TextStyle(
                    fontSize = 16.sp,
                    lineHeight = 20.sp,
                    textAlign = TextAlign.Center,
                ),
                color = SubtleInk,
            )
            Spacer(Modifier.height(54.dp))
            Box(
                modifier = Modifier
                    .size(width = 230.dp, height = 80.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(LemonGreen)
                    .clickable(onClick = onScan)
                    .semantics {
                        role = SemanticsRole.Button
                        label = "开始扫描"
                        onClick = { onScan() }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "开始扫描",
                    modifier = Modifier.fillMaxWidth(),
                    style = TextStyle(
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Normal,
                        textAlign = TextAlign.Center,
                    ),
                    color = Color.White,
                )
            }
            backgroundStatus()
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 10.dp, bottom = 10.dp)
                .size(24.dp)
                .clickable(onClick = onTogglePanel)
                .semantics {
                    role = SemanticsRole.Button
                    label = if (expanded) "收起功能面板" else "展开功能面板"
                    onClick = { onTogglePanel() }
                },
            contentAlignment = Alignment.Center,
        ) {
            LemonSparkle(expanded = expanded, modifier = Modifier.size(24.dp))
        }
    }
}

@Composable
fun LemonLogo(modifier: Modifier = Modifier) {
    CachedIcon(
        image = AppIcons.SparklingLine,
        size = 220.dp,
        tint = LemonGold,
        modifier = modifier.padding(20.dp),
    )
}

@Composable
fun LemonSparkle(
    modifier: Modifier = Modifier,
    expanded: Boolean = false,
) {
    CachedIcon(
        image = if (expanded) AppIcons.SidebarFoldLine else AppIcons.SidebarUnfoldLine,
        size = 24.dp,
        tint = LemonGold,
        modifier = modifier,
    )
}

enum class ToolIconKind {
    BigFile,
    Duplicate,
    SimilarPhoto,
    Clean,
    Privacy,
    Uninstall,
    Startup,
    Disk,
    Rules,
    System,
}

data class ToolEntry(
    val page: LemonPage,
    val title: String,
    val description: String,
    val icon: ToolIconKind,
)

val toolEntries = listOf(
    ToolEntry(LemonPage.BigFiles, "大文件清理", "查找 50MB 以上的文件", ToolIconKind.BigFile),
    ToolEntry(LemonPage.Duplicates, "重复文件清理", "查找内容一样的文件", ToolIconKind.Duplicate),
    ToolEntry(LemonPage.SimilarPhotos, "相似照片清理", "快速查找相似照片", ToolIconKind.SimilarPhoto),
    ToolEntry(LemonPage.Junk, "一键清理", "清理系统、应用与上网垃圾", ToolIconKind.Clean),
    ToolEntry(LemonPage.Uninstaller, "应用卸载", "强力卸载已安装应用", ToolIconKind.Uninstall),
    ToolEntry(LemonPage.Privacy, "隐私清理", "清理浏览器内敏感信息", ToolIconKind.Privacy),
    ToolEntry(LemonPage.StartupItems, "启动项管理", "快速停用开机自启应用", ToolIconKind.Startup),
    ToolEntry(LemonPage.Disk, "磁盘空间分析", "深度分析存储情况", ToolIconKind.Disk),
    ToolEntry(LemonPage.Rules, "清理规则", "查看内置清理规则库", ToolIconKind.Rules),
    ToolEntry(LemonPage.System, "系统信息", "运行环境与技术支持", ToolIconKind.System),
)

@Composable
fun ToolGridPanel(onOpenTool: (LemonPage) -> Unit) {
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(top = 38.dp, bottom = 50.dp, start = 8.dp, end = 8.dp),
            verticalArrangement = VerticalArrangement.spacedBy(0.dp),
        ) {
            for (rowIndex in 0 until ((toolEntries.size + 1) / 2)) {
                Row(modifier = Modifier.fillMaxWidth().height(128.dp)) {
                    val first = rowIndex * 2
                    ToolTile(
                        entry = toolEntries[first],
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        onOpen = onOpenTool,
                    )
                    if (first + 1 < toolEntries.size) {
                        ToolTile(
                            entry = toolEntries[first + 1],
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            onOpen = onOpenTool,
                        )
                    } else {
                        Spacer(Modifier.weight(1f).fillMaxHeight())
                    }
                }
            }
        }
        Text(
            "Lemon Cleaner · KMP 移植版",
            style = TextStyle(fontSize = 12.sp),
            color = SubtleInk,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 24.dp, bottom = 16.dp),
        )
    }
}

@Composable
private fun ToolTile(
    entry: ToolEntry,
    modifier: Modifier,
    onOpen: (LemonPage) -> Unit,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable { onOpen(entry.page) }
            .semantics {
                role = SemanticsRole.Button
                label = "打开 ${entry.title}"
                onClick = { onOpen(entry.page) }
            }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.Center,
        horizontalArrangement = HorizontalArrangement.spacedBy(14.dp),
    ) {
        ToolIcon(entry.icon, Modifier.size(52.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = VerticalArrangement.spacedBy(4.dp)) {
            Text(
                entry.title,
                style = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.Medium),
                color = ToolTitleInk,
            )
            Text(
                entry.description,
                style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Light),
                color = SubtleInk,
            )
        }
    }
}

@Composable
fun ToolIcon(kind: ToolIconKind, modifier: Modifier = Modifier) {
    val image = when (kind) {
        ToolIconKind.BigFile -> AppIcons.FileSearchLine
        ToolIconKind.Duplicate -> AppIcons.FileCopyLine
        ToolIconKind.SimilarPhoto -> AppIcons.GalleryLine
        ToolIconKind.Clean -> AppIcons.MagicLine
        ToolIconKind.Privacy -> AppIcons.ShieldKeyholeLine
        ToolIconKind.Uninstall -> AppIcons.DeleteBinLine
        ToolIconKind.Startup -> AppIcons.LoginBoxLine
        ToolIconKind.Disk -> AppIcons.PieChartLine
        ToolIconKind.Rules -> AppIcons.FileListLine
        ToolIconKind.System -> AppIcons.InformationLine
    }
    CachedIcon(
        image = image,
        size = 52.dp,
        tint = ToolIconInk,
        modifier = modifier,
    )
}

@Composable
fun BackgroundTaskStatus(
    controllers: AppControllers,
    onOpen: (LemonPage) -> Unit,
) {
    val task = controllers.activeBackgroundTask() ?: return
    Spacer(Modifier.height(8.dp))
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpen(task.page) }
            .semantics {
                role = SemanticsRole.Button
                label = "后台任务 ${task.text}"
                onClick = { onOpen(task.page) }
            },
    ) {
        Text(
            task.text,
            modifier = Modifier.fillMaxWidth(),
            style = TextStyle(
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
            ),
            color = LemonGreen,
        )
    }
}
