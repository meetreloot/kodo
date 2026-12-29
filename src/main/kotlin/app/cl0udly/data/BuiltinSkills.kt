package app.cl0udly.data

import java.io.File

/**
 * Skills that come with the app, the same as on the phone. Each is copied
 * once into OpenCode's skills folder; a later version replaces it only while it is still as the app left it, so a
 * skill you edited stays yours, and one you deleted doesn't come back.
 */
object BuiltinSkills {
    private val names = listOf("3d-website", "website", "web-animation", "past-chats", "fix-and-extend", "android-app", "game")

    /** Scripts the android-app and game skills run; what they downloaded and the signing key are not touched. */
    private val kits = listOf("android-setup.sh", "android-build.sh", "android-web.sh", "games-setup.sh")

    private fun seedKits(dir: File = File(System.getProperty("user.home"), ".cl0udly/kits")) = runCatching {
        dir.mkdirs()
        kits.forEach { n ->
            val bytes = BuiltinSkills::class.java.getResourceAsStream("/kits/$n")?.use { it.readBytes() } ?: return@forEach
            val f = File(dir, n)
            if (!f.isFile || !f.readBytes().contentEquals(bytes)) f.writeBytes(bytes)
        }
    }

    fun seed(configDir: File) {
        seedKits()
        val dir = File(configDir, "skills").also { it.mkdirs() }
        val seen = File(dir, ".cl0udly-builtin-seen")
        val had = runCatching { seen.readLines().toSet() }.getOrDefault(emptySet())
        names.forEach { name ->
            if (name in had && !File(dir, name).exists()) return@forEach
            val text = BuiltinSkills::class.java.getResourceAsStream("/skills/$name/SKILL.md")?.bufferedReader()?.use { it.readText() } ?: return@forEach
            val d = File(dir, name)
            val md = File(d, "SKILL.md")
            val mark = File(d, ".cl0udly-builtin")
            val untouched = md.isFile && mark.isFile && mark.readText().trim() == md.readText().hashCode().toString()
            if (md.exists() && !untouched) return@forEach
            if (untouched && md.readText() == text) return@forEach
            d.mkdirs(); md.writeText(text); mark.writeText(text.hashCode().toString())
            if (name !in had) seen.appendText("$name\n")
        }
    }
}
