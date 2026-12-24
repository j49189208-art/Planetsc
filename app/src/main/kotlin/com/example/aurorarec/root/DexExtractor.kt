package com.lbc.liblcat.planetsc.app.root

import java.io.File
import java.util.zip.ZipInputStream

/**
 * 把 APK 里的 classes*.dex 解压出来，供 `app_process` 启动 root 助手使用。
 *
 * 为什么必须解压：`app_process` 的 `-Djava.class.path` 指向 APK 时，
 * 多数设备上的 ART 无法直接加载 zip 内**压缩存储**的 dex（APK 里通常是 deflate），
 * 表现为类找不到。把 dex 解压成独立文件、以目录形式加入 classpath 才可靠。
 *
 * 同时也解决了多 dex 与 kotlin-stdlib 依赖：APK 里所有 dex 一起解出，
 * 助手用到的 kotlin.jvm.internal.* 才在 classpath 上。
 */
object DexExtractor {

    private const val TAG = "AuroraDex"

    /** 解压到应用私有缓存目录，返回存放 dex 的目录。 */
    fun extract(apkFile: File, targetDir: File): File? {
        return try {
            if (targetDir.exists()) targetDir.deleteRecursively()
            targetDir.mkdirs()

            ZipInputStream(apkFile.inputStream().buffered()).use { zip ->
                var count = 0
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    // 只要根目录的 classes.dex / classes2.dex / ...
                    val isRootDex = name.startsWith("classes") && name.endsWith(".dex") &&
                        !name.contains('/')
                    if (!isRootDex) {
                        zip.closeEntry()
                        continue
                    }
                    val out = File(targetDir, name)
                    out.outputStream().buffered().use { fileOut ->
                        zip.copyTo(fileOut, 64 * 1024)
                    }
                    zip.closeEntry()
                    count++
                }
                android.util.Log.d(TAG, "解出 $count 个 dex 到 ${targetDir.absolutePath}")
                if (count == 0) null else targetDir
            }
        } catch (t: Throwable) {
            android.util.Log.e(TAG, "解压 dex 失败", t)
            null
        }
    }

    /** 拼成 `-Djava.class.path=a.dex:b.dex` 需要的冒号分隔串。 */
    fun classPathOf(dir: File): String {
        val files = dir.listFiles { f -> f.name.endsWith(".dex") } ?: return dir.absolutePath
        return files.sortedBy { it.name }.joinToString(":") { it.absolutePath }
    }
}
