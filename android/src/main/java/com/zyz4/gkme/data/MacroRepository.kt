package com.zyz4.gkme.data

import android.content.Context
import com.zyz4.gkme.model.Macro
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 全局宏库：保存在应用私有目录 `filesDir/macros/<id>.json`。
 *
 * 宏与布局预设相互独立：布局里的宏按键只保存宏 id；切换/导入布局不会改变宏库，
 * 导入/导出宏也不会影响布局。
 */
@Singleton
class MacroRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val macrosDir: File
        get() {
            val dir = File(context.filesDir, "macros")
            if (!dir.exists()) dir.mkdirs()
            return dir
        }

    @Synchronized
    fun listMacros(): List<Macro> {
        val files = macrosDir.listFiles { file -> file.isFile && file.extension == "json" }
            ?: return emptyList()
        return files.mapNotNull { file ->
            runCatching { Macro.fromJson(file.readText()) }.getOrNull()
        }.sortedWith(compareBy<Macro> { it.createdAt }.thenBy { it.name.lowercase() })
    }

    @Synchronized
    fun loadMacro(id: String): Macro? {
        val file = fileFor(id)
        if (!file.exists()) return null
        return runCatching { Macro.fromJson(file.readText()) }.getOrNull()
    }

    @Synchronized
    fun saveMacro(macro: Macro): Macro {
        val normalized = macro.normalized()
        val id = normalized.id.ifBlank { UUID.randomUUID().toString() }
        val finalMacro = normalized.copy(id = id)
        val file = fileFor(id)
        val temp = File(file.parentFile, "$id.json.tmp")
        temp.writeText(finalMacro.toJson())
        if (file.exists()) file.delete()
        temp.renameTo(file)
        return finalMacro
    }

    @Synchronized
    fun deleteMacro(id: String) {
        fileFor(id).delete()
    }

    @Synchronized
    fun renameMacro(id: String, name: String): Macro? {
        val macro = loadMacro(id) ?: return null
        val trimmed = name.trim().ifEmpty { macro.name }
        val updated = macro.copy(name = trimmed).normalized()
        return saveMacro(updated)
    }

    /**
     * 导入一个导出的单宏 JSON：总是分配新 id，并在重名时自动追加序号，
     * 避免覆盖本机已有宏。
     */
    @Synchronized
    fun importMacro(json: String, fallbackName: String = ""): Macro {
        val parsed = Macro.fromJson(json)
        val baseName = parsed.name.ifBlank { fallbackName }.ifBlank { "Macro" }
        val name = uniqueName(baseName)
        return saveMacro(parsed.copy(id = UUID.randomUUID().toString(), name = name))
    }

    @Synchronized
    fun uniqueName(baseName: String): String {
        val existing = listMacros().map { it.name }.toSet()
        val base = baseName.trim().ifEmpty { "Macro" }
        if (base !in existing) return base
        var index = 2
        while ("$base ($index)" in existing) index++
        return "$base ($index)"
    }

    private fun fileFor(id: String): File {
        val safe = id.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(macrosDir, "$safe.json")
    }
}
