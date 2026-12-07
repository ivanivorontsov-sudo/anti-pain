package ru.ivanivorontsov.antipain

import android.content.Context
import androidx.annotation.Keep
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Runs through Shizuku as Android's shell user (ADB UID 2000).
 * It only operates on clone profiles named by this app and validates every
 * package/user argument before passing it to PackageManager shell commands.
 */
@Keep
class ContainerShellService() : IContainerShell.Stub() {

    @Keep
    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : this()

    override fun destroy() = exitProcess(0)

    override fun createProfile(parentUserId: Int, number: Int): String {
        if (parentUserId < 0 || number !in 1..99) return "Failure: invalid arguments"
        val output = run(
            90L,
            "pm", "create-user",
            "--profileOf", parentUserId.toString(),
            "--user-type", CLONE_PROFILE_TYPE,
            "$PROFILE_PREFIX $number",
        )
        val userId = Regex("""created user id (\d+)""", RegexOption.IGNORE_CASE)
            .find(output)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: return failure(output)
        if (userId <= 0) return "Failure: invalid user id"
        val started = run(30L, "am", "start-user", userId.toString())
        if (started.startsWith("Failure:", ignoreCase = true)) {
            run(30L, "pm", "remove-user", userId.toString())
            return failure(started)
        }
        return "Success:$userId"
    }

    override fun installExisting(packageName: String, userId: Int): String {
        if (!isPackage(packageName) || packageName == SELF_PACKAGE) return "Failure: invalid package"
        if (!isOurProfile(userId)) return "Failure: profile does not belong to Anti-Pain"
        return run(90L, "pm", "install-existing", "--user", userId.toString(), packageName)
    }

    override fun removeFromProfile(packageName: String, userId: Int): String {
        if (!isPackage(packageName) || packageName == SELF_PACKAGE) return "Failure: invalid package"
        if (!isOurProfile(userId)) return "Failure: profile does not belong to Anti-Pain"
        return run(90L, "pm", "uninstall", "--user", userId.toString(), packageName)
    }

    override fun removeProfile(userId: Int): String {
        if (!isOurProfile(userId)) return "Failure: profile does not belong to Anti-Pain"
        return run(90L, "pm", "remove-user", userId.toString())
    }

    override fun listProfiles(): String {
        val users = run("pm", "list", "users")
        val regex = Regex("""UserInfo\{(\d+):Anti-Pain Space (\d+):""")
        return users.lines().mapNotNull { line ->
            val match = regex.find(line) ?: return@mapNotNull null
            val userId = match.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val number = match.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            if (userId <= 0) return@mapNotNull null
            val packages = run("pm", "list", "packages", "--user", userId.toString(), "-3")
                .lineSequence()
                .map { it.trim().removePrefix("package:") }
                .filter { isPackage(it) && it != SELF_PACKAGE }
                .toList()
            userId.toString() + "|" + number + "|" + packages.joinToString(",")
        }.joinToString("\n")
    }

    private fun isOurProfile(userId: Int): Boolean {
        if (userId <= 0) return false
        val users = run("pm", "list", "users")
        return Regex("""UserInfo\{$userId:Anti-Pain Space \d+:""").containsMatchIn(users)
    }

    private fun run(vararg command: String): String = run(15L, *command)

    private fun run(timeoutSeconds: Long, vararg command: String): String {
        return try {
            val process = ProcessBuilder(*command).redirectErrorStream(true).start()
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { output.append(it).append('\n') }
                    }
                } catch (_: Exception) {
                    // The process exit code and captured output below describe the failure.
                }
            }.apply { isDaemon = true; start() }
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                reader.join(1_000)
                return "Failure: command timed out"
            }
            reader.join(2_000)
            val text = output.toString().trim()
            if (process.exitValue() == 0 && !text.startsWith("Error:", ignoreCase = true) &&
                !text.startsWith("Failure:", ignoreCase = true) &&
                !text.startsWith("Exception:", ignoreCase = true)
            ) {
                text
            } else {
                "Failure: $text"
            }
        } catch (e: Exception) {
            "Failure: " + (e.message ?: e.javaClass.simpleName)
        }
    }

    private fun failure(message: String): String =
        if (message.startsWith("Failure:", ignoreCase = true)) message
        else "Failure: " + message.ifBlank { "Android rejected the clone profile" }

    private fun isPackage(value: String): Boolean = PACKAGE_REGEX.matches(value)

    private companion object {
        const val SELF_PACKAGE = "ru.ivanivorontsov.antipain.realme15"
        const val PROFILE_PREFIX = "Anti-Pain Space"
        const val CLONE_PROFILE_TYPE = "android.os.usertype.profile.CLONE"
        val PACKAGE_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    }
}
