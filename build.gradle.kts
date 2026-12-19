import org.jetbrains.kotlin.konan.target.KonanTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compencil.compiler)
    alias(libs.plugins.xicons)
}

xicons {
    useXIcons {
        compencil()
    }
}

group = "cn.enaium.lemon"
version = "1.0.0"

kotlin {
    val nativeTargets = listOf(
        macosArm64(),
        linuxArm64(),
        linuxX64(),
        mingwX64(),
    )

    val konanBase = System.getenv("KONAN_DATA_DIR")
        ?: "${System.getProperty("user.home")}/.konan"
    val clang = File(konanBase, "dependencies").listFiles()
        ?.filter { it.isDirectory && it.name.startsWith("llvm-") }
        ?.sortedByDescending { it.name }
        ?.map { File(it, "bin/clang") }
        ?.firstOrNull { it.exists() }
        ?: File("clang")
    val arm64AtomicsObject = layout.buildDirectory.file("native/aarch64-outline-atomics.o")
    val compileArm64Atomics = tasks.register<Exec>("compileArm64Atomics") {
        val source = layout.projectDirectory.file("native/aarch64-outline-atomics.S")
        inputs.file(source)
        outputs.file(arm64AtomicsObject)
        doFirst { arm64AtomicsObject.get().asFile.parentFile.mkdirs() }
        commandLine(
            clang.absolutePath,
            "--target=aarch64-linux-gnu",
            "-c",
            source.asFile.absolutePath,
            "-o",
            arm64AtomicsObject.get().asFile.absolutePath,
        )
    }
    tasks.configureEach {
        if (name.startsWith("link") && name.endsWith("LinuxArm64")) {
            dependsOn(compileArm64Atomics)
        }
    }

    nativeTargets.forEach { target ->
        if (target.konanTarget == KonanTarget.LINUX_X64 || target.konanTarget == KonanTarget.LINUX_ARM64) {
            target.binaries.configureEach {
                // SDL symbols are resolved dynamically for window resizing, and libatomic
                // provides out-of-line atomics on Linux ARM64 (needed by HarfBuzz too).
                linkerOpts("-Wl,--export-dynamic", "-Wl,--as-needed", "-ldl")
                if (target.konanTarget == KonanTarget.LINUX_ARM64) {
                    linkerOpts(arm64AtomicsObject.get().asFile.absolutePath)
                    // sysinfo-kmp embeds Rust compiler_builtins with the same aarch64
                    // outline atomics symbols; both implementations are equivalent.
                    linkerOpts("-Wl,--allow-multiple-definition")
                }
            }
        }
        if (target.konanTarget == KonanTarget.MINGW_X64) {
            target.binaries.configureEach {
                // Build the Windows executable for the GUI subsystem so no console
                // window is allocated when the app is launched by double-click.
                linkerOpts("-mwindows")
            }
        }
        target.binaries.executable {
            entryPoint = "cn.enaium.lemon.main"
            baseName = "lemon-cleaner"
        }
    }

    applyDefaultHierarchyTemplate()

    sourceSets {
        val unixMain by creating {
            dependsOn(nativeMain.get())
        }
        val fstatatMain by creating {
            dependsOn(nativeMain.get())
        }
        val macosMain by getting {
            dependsOn(unixMain)
            dependsOn(fstatatMain)
        }
        val linuxMain by getting {
            dependsOn(unixMain)
        }
        val linuxArm64Main by getting {
            dependsOn(fstatatMain)
        }

        commonMain {
            dependencies {
                implementation(libs.compencil.runtime)
                implementation(libs.compencil.ui)
                implementation(libs.compencil.foundation)
                implementation(libs.compencil.material3)
                implementation(libs.compencil.geometry)
                implementation(libs.compencil.graphics)
                implementation(libs.compencil.lifecycle)
                implementation(libs.compencil.lifecycle.viewmodel)
                implementation(libs.compencil.platform)
                implementation(libs.compencil.platform.sdl)
                implementation(libs.compencil.thorvg)
                implementation(libs.filekit.core)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.io.core)
                implementation(libs.xicons.core)
                compileOnly(libs.xicons.remix)
                implementation(libs.navigation.runtime)
                implementation(libs.navigation.ui)
                implementation(libs.sysinfo.kmp)
            }
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.compencil.renderer)
        }
    }
}
