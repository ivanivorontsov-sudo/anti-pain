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
        + "    // Experimental crash suppressors are intentionally not initialized.\n"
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



def patch_launch_intent_null_safety() -> None:
    path = BASE / "fake/frameworks/BPackageManager.java"
    content = read(path)
    start_marker = "    public Intent getLaunchIntentForPackage(String packageName, int userId) {"
    end_marker = "    public ResolveInfo resolveService("
    start = content.find(start_marker)
    end = content.find(end_marker, start)
    if start < 0 or end < 0:
        raise RuntimeError("Could not locate BPackageManager launch-intent method")

    reviewed_source = content[start:end]
    if "ris.get(0).activityInfo.packageName" not in reviewed_source:
        raise RuntimeError("Launch-intent method no longer matches the reviewed unsafe source")

    replacement = """    public Intent getLaunchIntentForPackage(String packageName, int userId) {
        if (packageName == null || packageName.length() == 0) {
            return null;
        }

        if (shouldUseFallbackMode()) {
            Log.w(TAG, "Using fallback launch intent for " + packageName + " due to service failures");
            return createFallbackLaunchIntent(packageName);
        }

        Intent intentToResolve = new Intent(Intent.ACTION_MAIN);
        intentToResolve.addCategory(Intent.CATEGORY_INFO);
        intentToResolve.setPackage(packageName);

        List<ResolveInfo> ris = queryIntentActivities(
                intentToResolve,
                0,
                intentToResolve.resolveTypeIfNeeded(
                        BlackBoxCore.getContext().getContentResolver()),
                userId
        );

        ActivityInfo launchActivity = findLaunchableActivity(ris, packageName);
        if (launchActivity == null) {
            // Metadata-only CATEGORY_INFO entries are not launchable.
            intentToResolve.removeCategory(Intent.CATEGORY_INFO);
            intentToResolve.addCategory(Intent.CATEGORY_LAUNCHER);
            ris = queryIntentActivities(
                    intentToResolve,
                    0,
                    intentToResolve.resolveTypeIfNeeded(
                            BlackBoxCore.getContext().getContentResolver()),
                    userId
            );
            launchActivity = findLaunchableActivity(ris, packageName);
        }

        if (launchActivity == null) {
            Log.i(TAG, "No launchable activity for package " + packageName);
            return null;
        }

        Intent intent = new Intent(intentToResolve);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        intent.setClassName(launchActivity.packageName, launchActivity.name);
        return intent;
    }

    private ActivityInfo findLaunchableActivity(List<ResolveInfo> results, String packageName) {
        if (results == null || results.isEmpty()) {
            return null;
        }

        for (ResolveInfo resolveInfo : results) {
            if (resolveInfo == null || resolveInfo.activityInfo == null) {
                continue;
            }

            ActivityInfo activityInfo = resolveInfo.activityInfo;
            if (activityInfo.packageName == null || activityInfo.packageName.length() == 0
                    || activityInfo.name == null || activityInfo.name.length() == 0) {
                continue;
            }
            if (!packageName.equals(activityInfo.packageName)) {
                continue;
            }
            return activityInfo;
        }
        return null;
    }

    private Intent createFallbackLaunchIntent(String packageName) {
        try {
            Intent intent = BlackBoxCore.getContext()
                    .getPackageManager()
                    .getLaunchIntentForPackage(packageName);
            if (intent != null) {
                intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                return intent;
            }
        } catch (Exception e) {
            Log.w(TAG, "Fallback launch intent failed for " + packageName, e);
        }

        Log.i(TAG, "No host launcher activity for fallback package " + packageName);
        return null;
    }
"""
    content = content[:start] + replacement + "\n" + content[end:]
    write(path, content)


def patch_google_provider_routing() -> None:
    path = BASE / "fake/service/IActivityManagerProxy.java"
    content = read(path)
    old = """                if (auth.equals("settings")
                        || auth.equals("media")
                        || auth.equals("telephony")
                        || ((String) auth).contains("com.google.android.gms")
                        || ((String) auth).contains("com.android.vending")
                        || ((String) auth).contains("com.google.android.gsf")
                        || auth.equals("com.google.android.gms.chimera")
                        || auth.equals("com.huawei.android.launcher.settings")
                        || auth.equals("com.hihonor.android.launcher.settings")) {"""
    new = """                if (auth.equals("settings")
                        || auth.equals("media")
                        || auth.equals("telephony")
                        || auth.equals("com.huawei.android.launcher.settings")
                        || auth.equals("com.hihonor.android.launcher.settings")) {"""
    content = replace_once(
        content, old, new,
        "Route Google providers through the virtual provider manager",
    )
    write(path, content)


def patch_fake_play_store_metadata() -> None:
    path = BASE / "fake/service/IPackageManagerProxy.java"
    content = read(path)

    fake_branch = """            if ("com.android.vending".equals(packageName)) {
                return createFakeGooglePlayServicesPackageInfo();
            }
"""
    content = replace_once(
        content, fake_branch, "",
        "Remove fabricated Google Play Store package metadata",
    )

    start_marker = "        private PackageInfo createFakeGooglePlayServicesPackageInfo() {"
    end_marker = "\n    }\n\n    @ProxyMethod(\"getPackageUid\")"
    start = content.find(start_marker)
    end = content.find(end_marker, start)
    if start < 0 or end < 0:
        raise RuntimeError("Could not locate fabricated Play Store PackageInfo helper")
    content = content[:start] + content[end:]

    installer_start_marker = '    @ProxyMethod("getInstallerPackageName")'
    installer_end_marker = '    @ProxyMethod("getSharedLibraries")'
    start = content.find(installer_start_marker)
    end = content.find(installer_end_marker, start)
    if start < 0 or end < 0:
        raise RuntimeError("Could not locate fabricated installer-package hook")
    installer_hook = """    @ProxyMethod("getInstallerPackageName")
    public static class GetInstallerPackageName extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

"""
    content = content[:start] + installer_hook + content[end:]
    if "createFakeGooglePlayServicesPackageInfo" in content:
        raise RuntimeError("A fabricated Play Store PackageInfo reference remains")
    if 'return "com.android.vending";' in content:
        raise RuntimeError("A fabricated Play Store installer response remains")
    write(path, content)



def patch_application_creation_fallback() -> None:
    path = BASE / "app/BActivityThread.java"
    content = read(path)

    start_marker = """            if (application == null) {
                Slog.w(TAG, "makeApplication returned null, attempting fallback creation");"""
    end_marker = """            if (application == null) {
                Slog.e(TAG, "makeApplication application Error! All attempts failed");"""
    start = content.find(start_marker)
    end = content.find(end_marker, start)
    if start < 0 or end < 0:
        raise RuntimeError("Could not locate the unsafe default-Application fallback")

    replacement = """            if (application == null) {
                Slog.w(TAG, "Framework makeApplication returned null; restoring the declared Application class");
                application = createApplicationWithFallback(applicationInfo);
            }
"""
    content = content[:start] + replacement + content[end:]

    old_class_line = "Class<?> appClass = classLoader.loadClass(appInfo.className);"
    count = content.count(old_class_line)
    if count != 2:
        raise RuntimeError(
            "Expected both Application fallback loaders to handle a missing class name, "
            + "found " + str(count)
        )
    new_class_lines = """String applicationClassName = appInfo.className;
            if (applicationClassName == null || applicationClassName.length() == 0) {
                applicationClassName = Application.class.getName();
            }
            Class<?> appClass = classLoader.loadClass(applicationClassName);"""
    content = content.replace(old_class_line, new_class_lines)

    if "makeApplication(true, null)" in content:
        raise RuntimeError("The default-Application fallback is still present")
    if "createApplicationWithFallback(applicationInfo)" not in content:
        raise RuntimeError("Declared Application fallback is not wired into handleBindApplication")
    write(path, content)



def patch_application_context_attachment() -> None:
    path = BASE / "app/BActivityThread.java"
    content = read(path)
    if "import android.content.ContextWrapper;" not in content:
        raise RuntimeError("ContextWrapper import is missing from BActivityThread")

    # The vendor engine has two fallback Application constructors. Both must
    # attach through ContextWrapper, which actually declares attachBaseContext.
    old_declaration = 'Method attachBaseContext = Application.class.getDeclaredMethod("attachBaseContext", Context.class);'
    if content.count(old_declaration) != 2:
        raise RuntimeError(
            "Expected both Application fallback paths to use the same invalid "
            "attachBaseContext lookup"
        )
    content = content.replace(
        old_declaration,
        'Method attachBaseContext = ContextWrapper.class.getDeclaredMethod("attachBaseContext", Context.class);',
    )

    ensure_start_marker = "    private void ensureApplicationBaseContext(Application application, android.content.pm.ApplicationInfo appInfo) {"
    ensure_end_marker = "    private Context createFallbackContext("
    ensure_start = content.find(ensure_start_marker)
    ensure_end = content.find(ensure_end_marker, ensure_start)
    if ensure_start < 0 or ensure_end < 0:
        raise RuntimeError("Could not locate Application base-context fallback method")

    ensure_replacement = """    private boolean hasUsableContextChain(Context context) {
        Context current = context;
        for (int depth = 0; depth < 16; depth++) {
            if (current == null) {
                return false;
            }
            if (!(current instanceof ContextWrapper)) {
                return true;
            }
            Context base = ((ContextWrapper) current).getBaseContext();
            if (base == null || base == current) {
                return false;
            }
            current = base;
        }
        return false;
    }

    private ContextWrapper findFirstContextWrapperWithoutBase(Context context) {
        Context current = context;
        for (int depth = 0; depth < 16; depth++) {
            if (current == null || !(current instanceof ContextWrapper)) {
                return null;
            }
            ContextWrapper wrapper = (ContextWrapper) current;
            Context base = wrapper.getBaseContext();
            if (base == null) {
                return wrapper;
            }
            if (base == current) {
                return null;
            }
            current = base;
        }
        return null;
    }

    private void ensureApplicationBaseContext(Application application, android.content.pm.ApplicationInfo appInfo) {
        if (application == null) {
            throw new IllegalArgumentException("Application instance is null");
        }

        ContextWrapper incompleteWrapper = findFirstContextWrapperWithoutBase(application);
        if (incompleteWrapper == null && hasUsableContextChain(application)) {
            Slog.d(TAG, "Application context chain is already valid: " + appInfo.className);
            return;
        }
        if (incompleteWrapper == null) {
            throw new IllegalStateException(
                    "Application context chain is cyclic or deeper than 16 wrappers: " + appInfo.className);
        }

        Context packageContext = createPackageContext(appInfo);
        if (packageContext == null || !hasUsableContextChain(packageContext)) {
            packageContext = createFallbackContext(appInfo.packageName);
        }
        if (packageContext == null || !hasUsableContextChain(packageContext)) {
            throw new IllegalStateException("Could not create a usable context for " + appInfo.className);
        }

        try {
            attachApplicationBaseContext(incompleteWrapper, packageContext);
        } catch (Exception error) {
            throw new IllegalStateException(
                    "Could not attach a missing ContextWrapper base to " + appInfo.className, error);
        }

        if (!hasUsableContextChain(application)) {
            throw new IllegalStateException(
                    "Application context chain is still incomplete after repair: " + appInfo.className);
        }
        Slog.i(TAG, "Repaired incomplete Application context chain: " + appInfo.className);
    }

    private void attachApplicationBaseContext(ContextWrapper wrapper, Context packageContext) throws Exception {
        Class<?> current = wrapper.getClass();
        while (current != null && ContextWrapper.class.isAssignableFrom(current)) {
            try {
                Method attachBaseContext = current.getDeclaredMethod(
                        "attachBaseContext", Context.class);
                attachBaseContext.setAccessible(true);
                attachBaseContext.invoke(wrapper, packageContext);
                return;
            } catch (NoSuchMethodException ignored) {
                current = current.getSuperclass();
            }
        }
        throw new NoSuchMethodException(
                "No attachBaseContext(Context) method found for " + wrapper.getClass().getName());
    }

"""
    content = content[:ensure_start] + ensure_replacement + content[ensure_end:]
    bind_marker = """            mInitialApplication = application;
            BRActivityThread.get(BlackBoxCore.mainThread())._set_mInitialApplication(mInitialApplication);"""
    bind_replacement = """            // makeApplication() can return an Application with a nested ContextWrapper
            // whose base context is still null. Repair the whole chain before providers
            // or Application.onCreate() can call Context APIs.
            ensureApplicationBaseContext(application, applicationInfo);
            mInitialApplication = application;
            BRActivityThread.get(BlackBoxCore.mainThread())._set_mInitialApplication(mInitialApplication);"""
    content = replace_once(
        content, bind_marker, bind_replacement,
        "Repair Application context before provider installation and onCreate",
    )


    minimal_start_marker = "    private Application createMinimalApplication(Context packageContext, String packageName) {"
    minimal_end_marker = "    public static class AppBindData {"
    minimal_start = content.find(minimal_start_marker)
    minimal_end = content.find(minimal_end_marker, minimal_start)
    if minimal_start < 0 or minimal_end < 0:
        raise RuntimeError("Could not locate minimal Application fallback method")
    minimal = content[minimal_start:minimal_end]

    old_minimal_attach = """                    Method attachBaseContext = ContextWrapper.class.getDeclaredMethod("attachBaseContext", Context.class);
                    attachBaseContext.setAccessible(true);
                    attachBaseContext.invoke(app, packageContext);
                    Slog.d(TAG, "Successfully attached base context to minimal application for " + packageName);"""
    new_minimal_attach = """                    attachApplicationBaseContext(app, packageContext);
                    if (app.getBaseContext() == null) {
                        throw new IllegalStateException("Minimal Application base context is still null");
                    }
                    Slog.d(TAG, "Successfully attached base context to minimal application for " + packageName);"""
    minimal = replace_once(
        minimal, old_minimal_attach, new_minimal_attach,
        "Verify the minimal Application base context",
    )
    old_minimal_catch = """                } catch (Exception e) {
                    Slog.w(TAG, "Could not attach base context to minimal application: " + e.getMessage());
                }"""
    new_minimal_catch = """                } catch (Exception e) {
                    Slog.e(TAG, "Could not attach base context to minimal application", e);
                    return null;
                }"""
    minimal = replace_once(
        minimal, old_minimal_catch, new_minimal_catch,
        "Do not return a minimal Application without a base context",
    )
    old_null_context = """            } else {
                Slog.w(TAG, "Package context is null, cannot attach base context to minimal application");
            }"""
    new_null_context = """            } else {
                Slog.w(TAG, "Package context is null, cannot attach base context to minimal application");
                return null;
            }"""
    minimal = replace_once(
        minimal, old_null_context, new_null_context,
        "Reject a minimal Application with no package context",
    )
    content = content[:minimal_start] + minimal + content[minimal_end:]

    if 'Application.class.getDeclaredMethod("attachBaseContext", Context.class)' in content:
        raise RuntimeError("Invalid Application.attachBaseContext reflection remains")
    if "ensureApplicationBaseContext(application, applicationInfo);" not in content:
        raise RuntimeError("The normal Application creation path is not repairing its context chain")
    if "findFirstContextWrapperWithoutBase" not in content:
        raise RuntimeError("Nested ContextWrapper validation is missing")
    write(path, content)




def patch_virtual_provider_installation() -> None:
    path = BASE / "app/BActivityThread.java"
    content = read(path)

    providers_start = "    private void installProviders(Context context, String processName, List<ProviderInfo> provider) {"
    providers_end = "    public Object getPackageInfo() {"
    start = content.find(providers_start)
    end = content.find(providers_end, start)
    if start < 0 or end < 0:
        raise RuntimeError("Could not locate virtual ContentProvider installation method")

    providers_replacement = """    private void installProviders(Context context, String processName, List<ProviderInfo> provider) {
        long origId = Binder.clearCallingIdentity();
        try {
            if (provider == null || provider.isEmpty()) {
                Slog.w(TAG, "No virtual ContentProviders were returned for " + context.getPackageName());
                return;
            }

            String currentProcess = processName;
            if (currentProcess == null || currentProcess.length() == 0) {
                currentProcess = context.getPackageName();
            }
            Slog.i(TAG, "Installing " + provider.size() + " virtual ContentProviders for "
                    + context.getPackageName() + " process=" + currentProcess);

            for (ProviderInfo providerInfo : provider) {
                if (providerInfo == null) {
                    Slog.w(TAG, "Skipping null virtual ProviderInfo");
                    continue;
                }

                String providerProcess = providerInfo.processName;
                if (providerProcess == null || providerProcess.length() == 0) {
                    providerProcess = providerInfo.packageName;
                }
                String name = providerInfo.name == null ? "<unnamed>" : providerInfo.name;
                String authority = providerInfo.authority == null ? "<no-authority>" : providerInfo.authority;

                if (providerInfo.name != null && isAntiDetectProvider(providerInfo.name)) {
                    Slog.w(TAG, "Skipping anti-detect ContentProvider: " + name);
                    continue;
                }

                boolean belongsToProcess = providerInfo.multiprocess
                        || currentProcess.equals(providerProcess)
                        || context.getPackageName().equals(providerProcess);
                if (!belongsToProcess) {
                    Slog.d(TAG, "Provider belongs to another process; skipping " + name
                            + " providerProcess=" + providerProcess);
                    continue;
                }

                Slog.d(TAG, "Installing virtual provider " + name + " authority=" + authority
                        + " process=" + providerProcess);
                try {
                    installProvider(BlackBoxCore.mainThread(), context, providerInfo, null);
                    Slog.i(TAG, "Installed virtual ContentProvider " + name + " authority=" + authority);
                } catch (Throwable error) {
                    Slog.e(TAG, "ActivityThread failed to install virtual ContentProvider "
                            + name + " authority=" + authority, error);

                    if (isProviderReflectionFailure(error) && context instanceof Application) {
                        Slog.w(TAG, "Using direct attachInfo fallback for provider " + name);
                        if (!installContentProvider((Application) context, providerInfo)) {
                            Slog.e(TAG, "Direct ContentProvider fallback also failed for " + name);
                        }
                    }
                }
            }
        } finally {
            Binder.restoreCallingIdentity(origId);
            ContentProviderDelegate.init();
        }
    }

    private static boolean isProviderReflectionFailure(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof NoSuchMethodException
                    || current instanceof IllegalAccessException
                    || current instanceof IllegalArgumentException
                    || current instanceof SecurityException
                    || "java.lang.reflect.InaccessibleObjectException".equals(
                            current.getClass().getName())) {
                return true;
            }
            // Do not fall back after InvocationTargetException: the provider
            // itself may already have run and thrown from onCreate().
            if (current instanceof java.lang.reflect.InvocationTargetException) {
                return false;
            }
            current = current.getCause();
        }
        return false;
    }

"""
    content = content[:start] + providers_replacement + content[end:]

    old_install_provider = """    public static void installProvider(Object mainThread, Context context, ProviderInfo providerInfo, Object holder) throws Throwable {
        Method installProvider = Reflector.findMethodByFirstName(mainThread.getClass(), "installProvider");
        if (installProvider != null) {
            installProvider.setAccessible(true);
            installProvider.invoke(mainThread, context, holder, providerInfo, false, true, true);
        }
    }
"""
    new_install_provider = """    public static void installProvider(Object mainThread, Context context, ProviderInfo providerInfo, Object holder) throws Throwable {
        Method method = findCompatibleInstallProviderMethod(mainThread.getClass(), context);
        if (method == null) {
            throw new NoSuchMethodException(
                    "No compatible ActivityThread.installProvider method on "
                            + mainThread.getClass().getName());
        }

        method.setAccessible(true);
        try {
            Class<?>[] parameters = method.getParameterTypes();
            if (parameters.length == 6) {
                method.invoke(mainThread, context, holder, providerInfo, false, true, true);
            } else if (parameters.length == 5) {
                method.invoke(mainThread, context, holder, providerInfo, false, true);
            } else {
                throw new NoSuchMethodException("Unsupported installProvider signature: " + method);
            }
        } catch (java.lang.reflect.InvocationTargetException error) {
            // Preserve provider exceptions. Retrying with a second attach path
            // after onCreate() has begun could execute a provider twice.
            throw error;
        }
    }

    private static Method findCompatibleInstallProviderMethod(Class<?> type, Context context) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Method candidate : current.getDeclaredMethods()) {
                if (!"installProvider".equals(candidate.getName())) {
                    continue;
                }

                Class<?>[] parameters = candidate.getParameterTypes();
                if (parameters.length == 6
                        && parameters[0].isAssignableFrom(context.getClass())
                        && parameters[1].getName().endsWith("ContentProviderHolder")
                        && parameters[2] == ProviderInfo.class
                        && parameters[3] == boolean.class
                        && parameters[4] == boolean.class
                        && parameters[5] == boolean.class) {
                    return candidate;
                }

                if (parameters.length == 5
                        && parameters[0].isAssignableFrom(context.getClass())
                        && parameters[1].getName().endsWith("IContentProvider")
                        && parameters[2] == ProviderInfo.class
                        && parameters[3] == boolean.class
                        && parameters[4] == boolean.class) {
                    return candidate;
                }
            }
        }
        return null;
    }
"""
    content = replace_once(
        content, old_install_provider, new_install_provider,
        "Select the Android-compatible ActivityThread.installProvider signature",
    )

    direct_start = "    private void installContentProvider(Application application, android.content.pm.ProviderInfo providerInfo) {"
    direct_end = "    private static boolean isAntiDetectProvider(String className) {"
    direct_start_index = content.find(direct_start)
    direct_end_index = content.find(direct_end, direct_start_index)
    if direct_start_index < 0 or direct_end_index < 0:
        raise RuntimeError("Could not locate direct ContentProvider fallback helper")

    direct_replacement = """    private boolean installContentProvider(Application application, android.content.pm.ProviderInfo providerInfo) {
        if (application == null || providerInfo == null || providerInfo.name == null) {
            Slog.w(TAG, "Cannot directly attach a null Application or ProviderInfo");
            return false;
        }
        if (isAntiDetectProvider(providerInfo.name)) {
            Slog.w(TAG, "Refusing direct attach of anti-detect provider: " + providerInfo.name);
            return false;
        }

        try {
            ClassLoader classLoader = application.getClassLoader();
            if (classLoader == null) {
                classLoader = ClassLoader.getSystemClassLoader();
            }
            android.content.ContentProvider contentProvider =
                    (android.content.ContentProvider) classLoader
                            .loadClass(providerInfo.name).newInstance();
            contentProvider.attachInfo(application, providerInfo);
            Slog.i(TAG, "Directly attached ContentProvider " + providerInfo.name
                    + " authority=" + providerInfo.authority);
            return true;
        } catch (Throwable error) {
            Slog.e(TAG, "Direct ContentProvider attach failed for " + providerInfo.name, error);
            return false;
        }
    }

"""
    content = content[:direct_start_index] + direct_replacement + content[direct_end_index:]

    if "Reflector.findMethodByFirstName(mainThread.getClass(), \"installProvider\")" in content:
        raise RuntimeError("Unsafe first-name ActivityThread.installProvider lookup remains")
    if "No virtual ContentProviders were returned" not in content:
        raise RuntimeError("Provider diagnostics were not inserted")
    if "FirebaseInitProvider" in content:
        raise RuntimeError("Do not hard-code a Firebase-only provider exception")
    write(path, content)



def patch_virtual_account_authenticator_binding() -> None:
    path = BASE / "core/system/accounts/BAccountManagerService.java"
    content = read(path)

    fields_marker = "        protected final BUserAccounts mAccounts;\n"
    fields_replacement = """        protected final BUserAccounts mAccounts;
        // The account authenticator is a virtual app service. Track both the
        // virtual service record and the host-side proxy ServiceConnection.
        private volatile boolean mVirtualServiceBound = false;
        private volatile boolean mHostServiceBound = false;
"""
    content = replace_once(
        content, fields_marker, fields_replacement,
        "Track virtual and host account-authenticator bindings",
    )

    old_unbind = """        private void unbind() {
            if (mAuthenticator != null) {
                mAuthenticator = null;
                mContext.unbindService(this);
            }
        }"""
    new_unbind = """        private void unbind() {
            mAuthenticator = null;

            if (mHostServiceBound) {
                try {
                    mContext.unbindService(this);
                } catch (IllegalArgumentException ignored) {
                    // The host-side bind may already have been disconnected.
                } finally {
                    mHostServiceBound = false;
                }
            }

            if (mVirtualServiceBound) {
                try {
                    BlackBoxCore.getBActivityManager().unbindService(this, mAccounts.userId);
                } catch (Exception error) {
                    Log.w(TAG, "Could not release virtual authenticator binding", error);
                } finally {
                    mVirtualServiceBound = false;
                }
            }
        }"""
    content = replace_once(
        content, old_unbind, new_unbind,
        "Release both sides of the virtual authenticator binding",
    )

    old_bind = """            int flags = Context.BIND_AUTO_CREATE;



            if (!mContext.bindService(intent, this, flags)) {
                if (Log.isLoggable(TAG, Log.VERBOSE)) {
                    Log.v(TAG, "bindService to " + componentName + " failed");
                }
                return false;
            }

            return true;"""
    new_bind = """            int flags = Context.BIND_AUTO_CREATE;

            // Resolve and start the authenticator inside the virtual package
            // manager first. Android itself can only bind to the host proxy
            // Service declared by Anti-Pain, not directly to this virtual GMS
            // component.
            Intent proxyIntent = BlackBoxCore.getBActivityManager().bindService(
                    intent, this, null, mAccounts.userId);
            if (proxyIntent == null) {
                Log.w(TAG, "Virtual authenticator could not be resolved: " + componentName);
                return false;
            }

            ComponentName proxyComponent = proxyIntent.getComponent();
            String hostPackage = BlackBoxCore.getHostPkg();
            if (proxyComponent == null || hostPackage == null
                    || !hostPackage.equals(proxyComponent.getPackageName())) {
                Log.w(TAG, "Virtual authenticator did not resolve to a host proxy: "
                        + componentName + " -> " + proxyComponent);
                return false;
            }

            mVirtualServiceBound = true;
            try {
                if (!mContext.bindService(proxyIntent, this, flags)) {
                    Log.w(TAG, "Host proxy bind failed for virtual authenticator: " + componentName);
                    unbind();
                    return false;
                }
                mHostServiceBound = true;
                return true;
            } catch (RuntimeException error) {
                Log.w(TAG, "Host proxy bind threw for virtual authenticator: " + componentName, error);
                unbind();
                return false;
            }"""
    content = replace_once(
        content, old_bind, new_bind,
        "Bind Google authenticator through the virtual service dispatcher",
    )

    if "mContext.bindService(intent, this, flags)" in content:
        raise RuntimeError("A direct host bind to the virtual authenticator remains")
    write(path, content)


def patch_android16_attribution_source_state() -> None:
    path = BASE / "utils/AttributionSourceUtils.java"
    content = read(path)

    start_marker = "    public static void fixAttributionSourceInArgs(Object[] args) {"
    end_marker = "\n    public static void fixAttributionSourceInBundle(Object bundle) {"
    start = content.find(start_marker)
    end = content.find(end_marker, start)
    if start < 0 or end < 0:
        raise RuntimeError("Could not locate AttributionSource argument normalizer")

    replacement = """    public static void fixAttributionSourceInArgs(Object[] args) {
        if (args == null) return;

        for (int i = 0; i < args.length; i++) {
            Object arg = args[i];
            if (arg == null) continue;
            String className = arg.getClass().getName();

            if ("android.content.AttributionSource".equals(className)) {
                Object hostSource = createHostAttributionSource();
                if (hostSource != null) {
                    args[i] = hostSource;
                    Slog.d(TAG, "Replaced virtual AttributionSource with the real host-process source");
                } else {
                    fixAttributionSourceUid(arg);
                    Slog.w(TAG, "Fell back to in-place AttributionSource identity normalization");
                }
            } else if (className.endsWith("AttributionSourceState")) {
                fixAttributionSourceUid(arg);
            } else if (className.contains("Bundle")) {
                fixAttributionSourceInBundle(arg);
            }
        }
    }

    private static Object createHostAttributionSource() {
        try {
            Class<?> sourceClass = Class.forName("android.content.AttributionSource");
            java.lang.reflect.Method factory = sourceClass.getMethod("myAttributionSource");
            Object source = factory.invoke(null);
            if (source == null) return null;

            // The Linux process belongs to Anti-Pain. Give Android the actual
            // Binder identity and package, rather than a virtual UID that the
            // operating system cannot know about.
            fixAttributionSourceUid(source);
            return source;
        } catch (Throwable error) {
            Slog.w(TAG, "Could not create host AttributionSource: " + error);
            return null;
        }
    }

    public static void fixAttributionSourceUid(Object attributionSource) {
        try {
            if (attributionSource == null) return;

            int hostUid = BlackBoxCore.getHostUid();
            String hostPackage = BlackBoxCore.getHostPkg();
            Class<?> sourceClass = attributionSource.getClass();

            java.lang.reflect.Field stateField = findField(
                    sourceClass, "mAttributionSourceState");
            Object state = stateField == null ? attributionSource : stateField.get(attributionSource);
            if (state == null) return;

            java.lang.reflect.Field uidField = findField(state.getClass(), "uid");
            java.lang.reflect.Field packageField = findField(state.getClass(), "packageName");
            boolean changed = false;

            if (uidField != null) {
                uidField.setAccessible(true);
                int oldUid = uidField.getInt(state);
                uidField.setInt(state, hostUid);
                changed = true;
                if (oldUid != hostUid) {
                    Slog.d(TAG, "Normalized AttributionSource UID " + oldUid + " -> " + hostUid);
                }
            }

            if (packageField != null) {
                packageField.setAccessible(true);
                packageField.set(state, hostPackage);
                changed = true;
            }

            if (!changed) {
                // Older Android releases may expose the source fields directly.
                java.lang.reflect.Field legacyUid = findField(sourceClass, "mUid");
                java.lang.reflect.Field legacyPackage = findField(sourceClass, "mPackageName");
                if (legacyUid != null) {
                    legacyUid.setAccessible(true);
                    legacyUid.setInt(attributionSource, hostUid);
                }
                if (legacyPackage != null) {
                    legacyPackage.setAccessible(true);
                    legacyPackage.set(attributionSource, hostPackage);
                }
            }
        } catch (Throwable error) {
            Slog.w(TAG, "Error normalizing AttributionSource: " + error);
        }
    }

    private static java.lang.reflect.Field findField(Class<?> type, String fieldName) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(fieldName);
            } catch (NoSuchFieldException ignored) {
                // Continue through the framework class hierarchy.
            }
        }
        return null;
    }
"""
    content = content[:start] + replacement + content[end:]

    if "myAttributionSource" not in content:
        raise RuntimeError("Host AttributionSource reconstruction was not inserted")
    if "Normalized AttributionSource UID" not in content:
        raise RuntimeError("AttributionSource UID diagnostics were not inserted")
    write(path, content)


def patch_google_system_account_manager_bridge() -> None:
    path = BASE / "fake/service/IAccountManagerProxy.java"
    content = read(path)

    for marker, import_line in (
        ("import top.niunaijun.blackbox.fake.frameworks.BAccountManager;\n",
         "import top.niunaijun.blackbox.BlackBoxCore;\n"),
        ("import top.niunaijun.blackbox.fake.frameworks.BAccountManager;\n",
         "import top.niunaijun.blackbox.app.BActivityThread;\n"),
        ("import top.niunaijun.blackbox.fake.frameworks.BAccountManager;\n",
         "import top.niunaijun.blackbox.core.GmsCore;\n"),
        ("import top.niunaijun.blackbox.fake.frameworks.BAccountManager;\n",
         "import top.niunaijun.blackbox.utils.MethodParameterUtils;\n"),
    ):
        if import_line not in content:
            content = replace_once(content, marker, marker + import_line, "Add system account bridge import")

    old = """    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        Slog.d(TAG, "call " + method.getName());
        return super.invoke(proxy, method, args);
    }
"""
    new = """    private static boolean isGoogleAccountProcess(String packageName, String processName) {
        if (GmsCore.isGoogleAppOrService(packageName)) {
            return true;
        }
        if (processName == null) {
            return false;
        }

        // Secondary processes such as com.android.vending:background and
        // com.google.android.gms.unstable retain their owning package here.
        String candidate = processName;
        int colon = candidate.indexOf(':');
        if (colon >= 0) {
            candidate = candidate.substring(0, colon);
        }
        if (GmsCore.isGoogleAppOrService(candidate)) {
            return true;
        }
        return candidate.startsWith("com.android.vending.")
                || candidate.startsWith("com.google.android.gms.")
                || candidate.startsWith("com.google.android.gsf.");
    }

    private static boolean shouldUseSystemAccountManager() {
        String packageName = BActivityThread.getAppPackageName();
        String processName = BActivityThread.getAppProcessName();
        boolean useSystem = isGoogleAccountProcess(packageName, processName);
        Slog.d(TAG, "AccountManager route package=" + packageName
                + " process=" + processName + " useSystem=" + useSystem);
        return useSystem;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        Slog.d(TAG, "call " + method.getName());

        if (shouldUseSystemAccountManager()) {
            // Google Play services and Play Store must ask Android's real
            // AccountManagerService to invoke an authenticator. Calling the
            // IAccountAuthenticator Binder directly from this app UID fails
            // Android 16's ACCOUNT_MANAGER signature-permission enforcement.
            MethodParameterUtils.replaceFirstUid(args);
            MethodParameterUtils.replaceAllAppPkg(args);

            String methodName = method.getName();
            if ("getAuthenticatorTypes".equals(methodName) || methodName.endsWith("AsUser")) {
                if (args != null) {
                    for (int i = 0; i < args.length; i++) {
                        if (args[i] instanceof Integer
                                && ((Integer) args[i]) == BActivityThread.getUserId()) {
                            args[i] = BlackBoxCore.getHostUserId();
                        }
                    }
                }
            }

            Slog.i(TAG, "Forwarding Google AccountManager call to Android system service: "
                    + methodName);
            try {
                return method.invoke(getBase(), args);
            } catch (java.lang.reflect.InvocationTargetException error) {
                throw error.getCause();
            }
        }

        return super.invoke(proxy, method, args);
    }
"""
    content = replace_once(content, old, new, "Route Google account calls through Android AccountManagerService")
    if "ACCOUNT_MANAGER signature-permission enforcement" not in content:
        raise RuntimeError("Google system AccountManager bridge diagnostics missing")
    write(path, content)


def patch_firebase_analytics_registrar_discovery() -> None:
    registrar_key = (
        "com.google.firebase.components:"
        "com.google.firebase.analytics.connector.internal.AnalyticsConnectorRegistrar"
    )

    # Firebase ComponentDiscovery queries services with GET_META_DATA. The
    # virtual PackageManager must route that query into the virtual profile and
    # remove only the known failing optional registrar from Suno's result.
    wrapper_path = BASE / "fake/frameworks/BPackageManager.java"
    wrapper = read(wrapper_path)
    query_marker = "    public List<ResolveInfo> queryBroadcastReceivers(Intent intent, int flags, String resolvedType, int userId) {"
    query_method = """    public List<ResolveInfo> queryIntentServices(Intent intent, int flags, int userId) {
        if (intent == null) {
            return Collections.emptyList();
        }
        try {
            IBPackageManagerService service = getService();
            if (service != null) {
                return service.queryIntentServices(intent, flags, userId);
            }
            Log.w(TAG, "PackageManager service is null for queryIntentServices");
        } catch (android.os.DeadObjectException error) {
            Log.w(TAG, "PackageManager service died during queryIntentServices; retrying", error);
            clearServiceCache();
            try {
                IBPackageManagerService service = getService();
                if (service != null) {
                    return service.queryIntentServices(intent, flags, userId);
                }
            } catch (Exception retryError) {
                Log.e(TAG, "queryIntentServices retry failed", retryError);
            }
        } catch (RemoteException error) {
            Log.e(TAG, "queryIntentServices failed", error);
        }
        return Collections.emptyList();
    }

"""
    if "public List<ResolveInfo> queryIntentServices(Intent intent, int flags, int userId)" not in wrapper:
        wrapper = replace_once(
            wrapper, query_marker, query_method + query_marker,
            "Expose virtual queryIntentServices through BPackageManager",
        )
    write(wrapper_path, wrapper)

    path = BASE / "fake/service/IPackageManagerProxy.java"
    content = read(path)
    hook_marker = '    @ProxyMethod("queryIntentReceivers")'
    query_hook = """    @ProxyMethod("queryIntentServices")
    public static class QueryIntentServices extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Intent intent = MethodParameterUtils.getFirstParam(args, Intent.class);
            if (intent == null) {
                return method.invoke(who, args);
            }

            // IPackageManager signatures differ across Android releases:
            // resolvedType is a String, flags may be int or long, and userId
            // follows the flags. Select the first numeric argument after Intent.
            int intentIndex = MethodParameterUtils.getIndex(args, Intent.class);
            int flags = 0;
            for (int i = intentIndex + 1; i < args.length; i++) {
                if (args[i] instanceof Integer || args[i] instanceof Long) {
                    flags = MethodParameterUtils.toInt(args[i]);
                    break;
                }
            }

            List<ResolveInfo> resolves = BlackBoxCore.getBPackageManager()
                    .queryIntentServices(intent, flags, BActivityThread.getUserId());

            if ("com.suno.android".equals(BActivityThread.getAppPackageName())
                    && resolves != null) {
                String registrarKey =
                        "com.google.firebase.components:com.google.firebase.analytics.connector.internal.AnalyticsConnectorRegistrar";
                for (ResolveInfo resolveInfo : resolves) {
                    if (resolveInfo == null || resolveInfo.serviceInfo == null
                            || resolveInfo.serviceInfo.metaData == null) {
                        continue;
                    }
                    if (resolveInfo.serviceInfo.metaData.containsKey(registrarKey)) {
                        resolveInfo.serviceInfo.metaData.remove(registrarKey);
                        Slog.w(TAG, "Skipped the failing optional Firebase Analytics registrar in Suno ComponentDiscovery");
                    }
                }
            }

            if (resolves == null) {
                resolves = java.util.Collections.emptyList();
            }
            if (method.getReturnType().getName().endsWith("ParceledListSlice")) {
                return ParceledListSliceCompat.create(resolves);
            }
            return resolves;
        }
    }

"""
    content = replace_once(
        content, hook_marker, query_hook + hook_marker,
        "Route Firebase ComponentDiscovery service queries through the virtual PackageManager",
    )

    # Keep a secondary safeguard for clients that fetch ServiceInfo directly
    # instead of using ComponentDiscovery's service query.
    old = """            ServiceInfo serviceInfo = BlackBoxCore.getBPackageManager().getServiceInfo(componentName, flags, BlackBoxCore.getUserId());
            if (serviceInfo != null)
                return serviceInfo;
"""
    new = """            ServiceInfo serviceInfo = BlackBoxCore.getBPackageManager().getServiceInfo(componentName, flags, BlackBoxCore.getUserId());
            if (serviceInfo != null) {
                if ("com.suno.android".equals(BActivityThread.getAppPackageName())
                        && serviceInfo.metaData != null
                        && serviceInfo.metaData.containsKey(
                                "com.google.firebase.components:com.google.firebase.analytics.connector.internal.AnalyticsConnectorRegistrar")) {
                    serviceInfo.metaData.remove(
                            "com.google.firebase.components:com.google.firebase.analytics.connector.internal.AnalyticsConnectorRegistrar");
                    Slog.w(TAG, "Skipped the failing optional Firebase Analytics registrar in ServiceInfo");
                }
                return serviceInfo;
            }
"""
    content = replace_once(
        content, old, new,
        "Keep a fallback filter for direct Suno ServiceInfo lookups",
    )
    if "Skipped the failing optional Firebase Analytics registrar in Suno ComponentDiscovery" not in content:
        raise RuntimeError("Firebase ComponentDiscovery registrar filter missing")
    if "queryIntentServices(intent, flags, BActivityThread.getUserId())" not in content:
        raise RuntimeError("Virtual Firebase queryIntentServices routing missing")
    write(path, content)



def patch_broadcast_user_routing() -> None:
    path = BASE / "fake/service/IActivityManagerProxy.java"
    content = read(path)

    class_marker = "    public static class BroadcastIntent extends MethodHook {"
    hook_marker = "        protected Object hook(Object who, Method method, Object[] args) throws Throwable {"
    helper_marker = "        int getIntentIndex(Object[] args) {"
    loop_marker = "            for (int i = 0; i < args.length; i++) {"

    class_start = content.find(class_marker)
    hook_start = content.find(hook_marker, class_start)
    helper_start = content.find(helper_marker, hook_start)
    if class_start < 0 or hook_start < 0 or helper_start < 0:
        raise RuntimeError("Could not locate the BroadcastIntent hook body")

    hook_body = content[hook_start:helper_start]
    if hook_body.count(loop_marker) != 1:
        raise RuntimeError("BroadcastIntent hook loop marker is not unique")
    loop_start = content.find(loop_marker, hook_start)
    if loop_start < 0 or loop_start >= helper_start:
        raise RuntimeError("Could not locate the BroadcastIntent hook loop")

    host_user_routing = """            // Virtual broadcasts were already routed to the requested BlackBox
            // profile above. The host Binder call must use the real Android
            // host user; forwarding USER_ALL (-1) from an app UID causes
            // INTERACT_ACROSS_USERS SecurityException on Android 16.
            int userIndex = args.length - 1;
            if (userIndex >= 0 && args[userIndex] instanceof Integer) {
                args[userIndex] = BlackBoxCore.getHostUserId();
            }

"""
    content = content[:loop_start] + host_user_routing + content[loop_start:]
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
        patch_launch_intent_null_safety()
        patch_google_provider_routing()
        patch_fake_play_store_metadata()
        patch_application_creation_fallback()
        patch_application_context_attachment()
        patch_virtual_provider_installation()
        patch_virtual_account_authenticator_binding()
        patch_android16_attribution_source_state()
        patch_google_system_account_manager_bridge()
        patch_firebase_analytics_registrar_discovery()
        patch_broadcast_user_routing()
        print(
            "Applied Anti-Pain engine fixes: safe launch-intent resolution, "
            "virtual Google providers and authentic package metadata, declared "
            "Application fallback with a valid base context, virtual account "
            "authenticator binding, Android 16 host AttributionSource routing, "
            "system-mediated Google accounts, Suno Firebase registrar isolation, "
            "host-user broadcast routing, transparent GMS calls, and complete "
            "split/native-library import."
        )
        return 0
    except Exception as error:
        print(f"Engine patch failed safely: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
