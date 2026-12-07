#!/usr/bin/env python3
"""Apply audited compatibility fixes to the pinned MaxCloner submodule.

The upstream submodule is kept intact and its original license notices remain
in place. This script applies narrow, checked changes only during CI checkout.
"""
from pathlib import Path
import sys

BASE = Path("vendor/MaxCloner/Bcore/src/main/java/top/niunaijun/blackbox")


def read(path: Path) -> str:
    if not path.is_file():
        raise RuntimeError(f"Expected engine source was not found: {path}")
    return path.read_text(encoding="utf-8")


def write(path: Path, content: str) -> None:
    path.write_text(content, encoding="utf-8")


def replace_once(content: str, old: str, new: str, label: str) -> str:
    count = content.count(old)
    if count != 1:
        raise RuntimeError(f"{label}: expected one source match, got {count}")
    return content.replace(old, new, 1)


def patch_crash_handlers() -> None:
    path = BASE / "BlackBoxCore.java"
    content = read(path)
    start = content.find("    static {\n        try {\n")
    end = content.find("\n    private ProcessType mProcessType;", start)
    if start < 0 or end < 0:
        raise RuntimeError("Could not locate the vendor crash-handler initializer")
    block = content[start:end]
    required = (
        "SimpleCrashFix.installSimpleFix();",
        "StackTraceFilter.install();",
        "SocialMediaAppCrashPrevention.initialize();",
        "DexCrashPrevention.initialize();",
        "NativeCrashPrevention.initialize();",
        "CrashMonitor.initialize();",
    )
    missing = [item for item in required if item not in block]
    if missing or not block.rstrip().endswith("}"):
        raise RuntimeError(
            "Crash-handler initializer did not match the reviewed source: "
            + ", ".join(missing)
        )
    content = (
        content[:start]
        + "    // Experimental crash suppressors are intentionally not initialized.\\n"
        + content[end:]
    )
    old_system_hook = """public static void installSystemHooks() {
        try {
            SimpleCrashFix.installSimpleFix();
            Slog.d(TAG, "System hooks installed successfully");
        } catch (Exception e) {
            Slog.e(TAG, "Failed to install system hooks", e);
        }
    }"""
    new_system_hook = """public static void installSystemHooks() {
        Slog.d(TAG, "Experimental crash suppressors remain disabled");
    }"""
    content = replace_once(
        content, old_system_hook, new_system_hook,
        "Disable the second crash-suppressor entry point",
    )
    if any(item in content for item in required):
        raise RuntimeError("A vendor crash suppressor remains initialized")
    write(path, content)


def patch_gms_proxy() -> None:
    path = BASE / "fake/service/GmsProxy.java"
    old = read(path)
    if "mock_gms_token_" not in old or "createMockAuthResult()" not in old:
        raise RuntimeError("GmsProxy no longer matches the reviewed mock-response source")

    # Keep the existing Binder bridge, but make it transparent. Calls and real
    # exceptions flow to the original GMS service without changing caller
    # package names or fabricating account/authentication results.
    transparent = """package top.niunaijun.blackbox.fake.service;

import android.os.IBinder;

import java.lang.reflect.Method;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.Slog;

public class GmsProxy extends BinderInvocationStub {
    public static final String TAG = "GmsProxy";

    public GmsProxy() {
        super(BRServiceManager.get().getService("gms"));
    }

    @Override
    protected Object getWho() {
        IBinder binder = BRServiceManager.get().getService("gms");
        if (binder == null) {
            Slog.w(TAG, "Google Play services Binder is not available");
            return null;
        }
        try {
            Class<?> stubClass = Class.forName(
                    "com.google.android.gms.common.api.internal.IGmsServiceBroker$Stub");
            Method asInterface = stubClass.getMethod("asInterface", IBinder.class);
            Object service = asInterface.invoke(null, binder);
            if (service == null) {
                Slog.w(TAG, "GMS Binder did not provide an interface");
            }
            return service;
        } catch (Throwable error) {
            Slog.e(TAG, "Could not obtain the original GMS interface", error);
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService("gms");
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    // No method hooks: ClassInvocationStub forwards every call unchanged to
    // the original service and propagates the original exception.
}
"""
    write(path, transparent)


def patch_hook_manager() -> None:
    path = BASE / "fake/hook/HookManager.java"
    content = read(path)
    for statement in (
        "            addInjector(new GoogleAccountManagerProxy());\n",
        "            addInjector(new AuthenticationProxy());\n",
    ):
        content = replace_once(content, statement, "", "Remove inactive mock auth proxy")
    for import_line in (
        "import top.niunaijun.blackbox.fake.service.GoogleAccountManagerProxy;\n",
        "import top.niunaijun.blackbox.fake.service.AuthenticationProxy;\n",
    ):
        content = replace_once(content, import_line, "", "Remove inactive mock auth import")
    write(path, content)


def patch_host_package_import() -> None:
    path = BASE / "BlackBoxCore.java"
    content = read(path)
    old = (
        "            return getBPackageManager().installPackageAsUser("
        "packageInfo.applicationInfo.sourceDir, InstallOption.installBySystem(), userId);"
    )
    new = (
        "            InstallOption importOption = InstallOption.installBySystem();\n"
        "            importOption.flags |= InstallOption.FLAG_STORAGE;\n"
        "            return getBPackageManager().installPackageAsUser("
        "packageInfo.applicationInfo.sourceDir, importOption, userId);"
    )
    content = replace_once(content, old, new, "Enable complete system-package import")
    write(path, content)


def patch_copy_executor() -> None:
    path = BASE / "core/system/pm/installer/CopyExecutor.java"
    content = read(path)
    content = replace_once(
        content,
        "if (!option.isFlag(InstallOption.FLAG_SYSTEM)) {",
        "if (!option.isFlag(InstallOption.FLAG_SYSTEM) "
        "|| option.isFlag(InstallOption.FLAG_STORAGE)) {",
        "Copy native libraries for imported system packages",
    )
    content = replace_once(
        content,
        "if (option.isFlag(InstallOption.FLAG_SYSTEM)) {\n"
        "            return result;\n"
        "        }",
        "if (option.isFlag(InstallOption.FLAG_SYSTEM) "
        "&& !option.isFlag(InstallOption.FLAG_STORAGE)) {\n"
        "            return result;\n"
        "        }",
        "Include split APKs for imported system packages",
    )
    write(path, content)


def patch_application_info() -> None:
    path = BASE / "core/system/pm/PackageManagerCompat.java"
    content = read(path)
    content = replace_once(
        content,
        "if (!p.installOption.isFlag(InstallOption.FLAG_SYSTEM)) {",
        "if (!p.installOption.isFlag(InstallOption.FLAG_SYSTEM) "
        "|| p.installOption.isFlag(InstallOption.FLAG_STORAGE)) {",
        "Expose copied native libraries to virtual system packages",
    )
    write(path, content)


def patch_gms_install_order() -> None:
    path = BASE / "core/GmsCore.java"
    content = read(path)
    if "import java.util.HashSet;" not in content:
        raise RuntimeError("GmsCore collection imports differ from the reviewed source")
    content = content.replace("HashSet", "LinkedHashSet")
    if "new HashSet" in content or "new LinkedHashSet" not in content:
        raise RuntimeError("Could not make Google component installation order deterministic")
    write(path, content)


def main() -> int:
    try:
        patch_crash_handlers()
        patch_gms_proxy()
        patch_hook_manager()
        patch_host_package_import()
        patch_copy_executor()
        patch_application_info()
        patch_gms_install_order()
        print(
            "Applied Anti-Pain engine fixes: native crash handling, transparent "
            "GMS calls, and complete split/native-library import."
        )
        return 0
    except Exception as error:
        print(f"Engine patch failed safely: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
