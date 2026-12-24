package com.lbc.liblcat.planetsc.app.root

import android.content.Context
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 生成一个可刷入的 Magisk 模块，用它把本应用变成系统应用并授予
 * `android.permission.CAPTURE_AUDIO_OUTPUT`。
 *
 * 为什么必须放进 /system/priv-app：privapp-permissions 白名单只对系统应用生效，
 * 用户安装的普通应用即使被写进白名单也拿不到签名级权限。
 *
 * 刷入后系统里会有「两份」本应用：用户安装的那份（数据在你平时用的这个里），
 * 和系统里的那份。特权内录由系统那份提供，两者共享同一套代码但安装 ID 不同。
 */
object MagiskModule {

    private const val MODULE_ID = "planetsc_privapp"
    private const val MODULE_VERSION = "1.0.0"

    /** 生成模块 zip，返回文件路径。失败返回 null。 */
    fun build(context: Context): File? {
        return try {
        val apk = File(context.applicationInfo.sourceDir)
        if (!apk.exists()) return null
        val pkg = context.packageName
        val out = File(context.cacheDir, "$MODULE_ID.zip")
        if (out.exists()) out.delete()

        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            put(zip, "module.prop", moduleProp())
            put(zip, "customize.sh", customizeScript(pkg))
            put(zip, "privapp-permissions-$pkg.xml", privappXml(pkg))
            // 模块里带着当前安装的 APK，刷入时复制到 priv-app。
            zip.putNextEntry(ZipEntry("base.apk"))
            apk.inputStream().use { it.copyTo(zip, 64 * 1024) }
            zip.closeEntry()
        }
        out
        } catch (_: Throwable) {
            null
        }
    }

    private fun moduleProp(): String = """
        |id=$MODULE_ID
        |name=Planetsc 特权内录
        |version=$MODULE_VERSION
        |versionCode=1
        |author=CodeAssist
        |description=把 Planetsc 装成系统应用并授予 CAPTURE_AUDIO_OUTPUT，从而支持绕过应用策略的系统内录音频。
        |""".trimMargin()

    private fun customizeScript(pkg: String): String = """
        |#!/system/bin/sh
        |SKIPUNZIP=0
        |
        |MODDIR=${'$'}{MODPATH}
        |PKG=$pkg
        |
        |ui_print "- 安装 Planetsc 特权内录模块"
        |
        |# 系统应用副本
        |mkdir -p "${'$'}MODDIR/system/priv-app/Planetsc"
        |cp -f "${'$'}MODDIR/base.apk" "${'$'}MODDIR/system/priv-app/Planetsc/Planetsc.apk"
        |set_perm_recursive "${'$'}MODDIR/system/priv-app/Planetsc" 0 0 0755 0644
        |
        |# 权限白名单
        |mkdir -p "${'$'}MODDIR/system/etc/permissions"
        |cp -f "${'$'}MODDIR/privapp-permissions-${'$'}PKG.xml" \
        |      "${'$'}MODDIR/system/etc/permissions/privapp-permissions-${'$'}PKG.xml"
        |set_perm "${'$'}MODDIR/system/etc/permissions/privapp-permissions-${'$'}PKG.xml" 0 0 0644
        |
        |# 模块包里不再保留 APK 本体，省一份空间
        |rm -f "${'$'}MODDIR/base.apk"
        |
        |ui_print "- 完成，重启后生效"
        |""".trimMargin()

    private fun privappXml(pkg: String): String = """
        |<?xml version="1.0" encoding="utf-8"?>
        |<permissions>
        |    <privapp-permissions package="$pkg">
        |        <permission name="android.permission.CAPTURE_AUDIO_OUTPUT" />
        |    </privapp-permissions>
        |</permissions>
        |""".trimMargin()

    private fun put(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    /**
     * 把模块 zip 复制到公共「下载」目录，用户可以用 Magisk App 直接刷入。
     * 走 MediaStore 而不是写外部存储路径，因此不需要额外存储权限。
     */
    fun saveToDownloads(context: Context, zipFile: File): android.net.Uri? {
        return try {
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME, "$MODULE_ID.zip")
            put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(
                android.provider.MediaStore.Downloads.RELATIVE_PATH,
                android.os.Environment.DIRECTORY_DOWNLOADS + "/Planetsc",
            )
        }
        val resolver = context.contentResolver
        val collection = android.provider.MediaStore.Downloads.getContentUri(
            android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY,
        )
        val uri = resolver.insert(collection, values) ?: return null
        resolver.openOutputStream(uri)?.use { out ->
            zipFile.inputStream().use { input -> input.copyTo(out) }
        } ?: return null
        uri
        } catch (_: Throwable) {
            null
        }
    }
}
