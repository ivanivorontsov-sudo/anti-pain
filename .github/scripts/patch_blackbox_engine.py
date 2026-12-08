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
            // Android 16 ContextImpl.getApplicationContext() returns
            // LoadedApk.getApplication(). The manual Application fallback above
            // must publish the same instance into LoadedApk before any provider
            // The Application is registered before virtual providers are installed.
            BRLoadedApk.get(loadedApk)._set_mApplication(application);
            if (BRLoadedApk.get(loadedApk).mApplication() != application) {
                throw new IllegalStateException(
                        "LoadedApk did not retain the virtual Application instance");
            }
            Slog.i(TAG, "Registered virtual Application in LoadedApk before provider installation: "
                    + application.getClass().getName());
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

                boolean belongsToProcess = currentProcess.equals(providerProcess);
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
    fallback_guard = """                    if (processName.equals(providerInfo.processName) ||
                            providerInfo.processName.equals(context.getPackageName()) || providerInfo.multiprocess) {"""
    fallback_replacement = """                    if (providerInfo != null && providerInfo.processName != null
                            && processName.equals(providerInfo.processName)) {"""
    content = replace_once(
        content, fallback_guard, fallback_replacement,
        "Require exact process ownership in the provider error fallback",
    )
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
    replacement = """package top.niunaijun.blackbox.utils;

import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.os.Process;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;

public final class AttributionSourceUtils {
    private static final String TAG = "AttributionSourceUtils";

    private AttributionSourceUtils() {
    }

    public static void fixAttributionSourceInArgs(Object[] args) {
        // The destination is unknown here. Leave the caller identity untouched;
        // ContentProviderStub performs normalization with provider-kind context.
    }

    public static void fixAttributionSourceInArgs(Object[] args, boolean virtualProvider) {
        if (args == null) return;
        for (int i = 0; i < args.length; i++) {
            Object value = args[i];
            if (value == null) continue;
            if (isAttributionSource(value)) {
                args[i] = normalizeForProvider(value, virtualProvider);
            } else if (value instanceof Bundle) {
                fixAttributionSourceInBundle((Bundle) value, virtualProvider);
            }
        }
    }

    public static Object createAttributionSourceForCurrentProcess(String attributionTag, Object next) {
        int uid = currentVirtualUid();
        String packageName = currentVirtualPackage();
        if (!isVirtualUid(uid) || packageName == null) {
            uid = BlackBoxCore.getHostUid();
            packageName = BlackBoxCore.getHostPkg();
        }
        return buildAttributionSource(
                uid, packageName, attributionTag, copyAttributionSourceChain(next, 0), null);
    }

    public static Object createAttributionSource(int uid, String packageName, String attributionTag) {
        return buildAttributionSource(uid, packageName, attributionTag, null, null);
    }

    private static Object normalizeForProvider(Object source, boolean virtualProvider) {
        int uid = virtualProvider ? currentVirtualUid() : BlackBoxCore.getHostUid();
        String packageName = virtualProvider ? currentVirtualPackage() : BlackBoxCore.getHostPkg();
        if (virtualProvider && (!isVirtualUid(uid) || packageName == null)) {
            Slog.w(TAG, "Virtual provider identity is not initialized; retaining original AttributionSource");
            return source;
        }

        String tag = stringValue(invokeNoArgs(source, "getAttributionTag"));
        Object next = copyAttributionSourceChain(invokeNoArgs(source, "getNext"), 0);
        return buildAttributionSource(uid, packageName, tag, next, source);
    }

    private static Object buildAttributionSource(
            int uid, String packageName, String attributionTag, Object next, Object original) {
        if (packageName == null || packageName.length() == 0) return null;
        try {
            Class<?> sourceClass = Class.forName("android.content.AttributionSource");
            if (Build.VERSION.SDK_INT >= 31) {
                Class<?> builderClass = Class.forName("android.content.AttributionSource$Builder");
                Constructor<?> constructor = builderClass.getConstructor(int.class);
                Object builder = constructor.newInstance(uid);
                invokeBuilder(builderClass, builder, "setPackageName", String.class, packageName);
                invokeBuilder(builderClass, builder, "setAttributionTag", String.class, attributionTag);

                if (next != null) {
                    invokeBuilder(builderClass, builder, "setNext", sourceClass, next);
                }
                if (original != null) {
                    copyIntProperty(original, builder, builderClass, "getDeviceId", "setDeviceId");
                    copyIntProperty(original, builder, builderClass, "getPid", "setPid");
                }
                return builderClass.getMethod("build").invoke(builder);
            }

            // AttributionSource is a public API starting at API 31. This branch
            // only serves vendor backports which expose it before that API.
            try {
                Constructor<?> constructor = sourceClass.getDeclaredConstructor(
                        int.class, String.class, String.class);
                constructor.setAccessible(true);
                return constructor.newInstance(uid, packageName, attributionTag);
            } catch (NoSuchMethodException ignored) {
                return null;
            }
        } catch (Throwable builderError) {
            Slog.w(TAG, "Public AttributionSource.Builder failed; using accessible-field fallback: "
                    + builderError.getClass().getSimpleName() + ": " + builderError.getMessage());
            return normalizeWithAccessibleFields(original, uid, packageName);
        }
    }

    private static void invokeBuilder(
            Class<?> builderClass, Object builder, String methodName,
            Class<?> parameterType, Object value) throws Exception {
        Method method = builderClass.getMethod(methodName, parameterType);
        method.invoke(builder, value);
    }

    private static void copyIntProperty(
            Object source, Object builder, Class<?> builderClass,
            String getterName, String setterName) {
        try {
            Object value = source.getClass().getMethod(getterName).invoke(source);
            if (value instanceof Integer) {
                builderClass.getMethod(setterName, int.class).invoke(builder, ((Integer) value).intValue());
            }
        } catch (NoSuchMethodException ignored) {
            // The field was introduced on a later Android release.
        } catch (Throwable error) {
            Slog.d(TAG, "Optional AttributionSource field " + getterName + " was not copied");
        }
    }

    private static Object normalizeWithAccessibleFields(Object source, int uid, String packageName) {
        if (source == null) return null;
        try {
            Field stateField = findField(source.getClass(), "mAttributionSourceState");
            Object state = source;
            if (stateField != null) {
                stateField.setAccessible(true);
                state = stateField.get(source);
            }
            if (state == null) return source;

            Field uidField = findField(state.getClass(), "uid");
            Field packageField = findField(state.getClass(), "packageName");
            if (uidField != null) {
                uidField.setAccessible(true);
                uidField.setInt(state, uid);
            }
            if (packageField != null) {
                packageField.setAccessible(true);
                packageField.set(state, packageName);
            }
            Slog.w(TAG, "AttributionSource Builder unavailable; accessible-field fallback applied");
        } catch (Throwable error) {
            Slog.e(TAG, "Could not normalize AttributionSource fallback", error);
        }
        return source;
    }

    private static void fixAttributionSourceInBundle(Bundle bundle, boolean virtualProvider) {
        for (String key : bundle.keySet()) {
            try {
                Object value = bundle.get(key);
                if (value == null) continue;
                if (isAttributionSource(value)) {
                    Object normalized = normalizeForProvider(value, virtualProvider);
                    if (normalized instanceof Parcelable) {
                        bundle.putParcelable(key, (Parcelable) normalized);
                    }
                } else if (value instanceof Bundle) {
                    fixAttributionSourceInBundle((Bundle) value, virtualProvider);
                }
            } catch (Throwable error) {
                Slog.w(TAG, "Could not normalize AttributionSource in Bundle key " + key, error);
            }
        }
    }

    private static boolean isAttributionSource(Object value) {
        return value != null
                && "android.content.AttributionSource".equals(value.getClass().getName());
    }

    private static Object invokeNoArgs(Object receiver, String methodName) {
        try {
            return receiver.getClass().getMethod(methodName).invoke(receiver);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String stringValue(Object value) {
        return value instanceof String ? (String) value : null;
    }

    private static Object copyAttributionSourceChain(Object next, int depth) {
        if (next == null || depth >= 32) return next;

        Object uidValue = invokeNoArgs(next, "getUid");
        Object packageValue = invokeNoArgs(next, "getPackageName");
        if (!(uidValue instanceof Integer) || !(packageValue instanceof String)) {
            return next;
        }

        Object copiedNext = copyAttributionSourceChain(invokeNoArgs(next, "getNext"), depth + 1);
        String tag = stringValue(invokeNoArgs(next, "getAttributionTag"));
        return buildAttributionSource(
                ((Integer) uidValue).intValue(), (String) packageValue, tag, copiedNext, next);
    }

    private static int currentVirtualUid() {
        try {
            return BActivityThread.getBUid();
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static String currentVirtualPackage() {
        try {
            return BActivityThread.getAppPackageName();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isVirtualUid(int uid) {
        return uid > Process.FIRST_APPLICATION_UID && uid <= Process.LAST_APPLICATION_UID;
    }

    private static Field findField(Class<?> type, String fieldName) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(fieldName);
            } catch (NoSuchFieldException ignored) {
                // Search the next superclass.
            }
        }
        return null;
    }
}
"""
    write(path, replacement)
    patch_attribution_source_constructor_proxy()
    patch_content_provider_stub_identity()
    patch_content_provider_identity_routing()


def patch_attribution_source_constructor_proxy() -> None:
    path = BASE / "fake/service/IAttributionSourceProxy.java"
    content = read(path)
    replacement = """package top.niunaijun.blackbox.fake.service;

import java.lang.reflect.Method;

import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;
import top.niunaijun.blackbox.utils.AttributionSourceUtils;
import top.niunaijun.blackbox.utils.Slog;

public class IAttributionSourceProxy extends ClassInvocationStub {
    public static final String TAG = "IAttributionSourceProxy";

    public IAttributionSourceProxy() {
        super();
    }

    @Override
    protected Object getWho() {
        return null;
    }

    @Override
    protected void inject(Object base, Object proxy) {
        Slog.d(TAG, "AttributionSource constructor proxy initialized");
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @ProxyMethod("AttributionSource")
    public static class AttributionSourceConstructor extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            String tag = null;
            Object next = null;
            if (args != null) {
                if (args.length > 2 && args[2] instanceof String) {
                    tag = (String) args[2];
                }
                if (args.length > 3) {
                    next = args[3];
                }
            }
            Object source = AttributionSourceUtils.createAttributionSourceForCurrentProcess(tag, next);
            return source != null ? source : method.invoke(who, args);
        }
    }

    @ProxyMethod("fromParcel")
    public static class FromParcel extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // Keep the UID/package chain encoded in the parcel. The provider-aware
            // ContentProviderStub normalizes it only after destination is known.
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("enforceCallingUid")
    public static class EnforceCallingUid extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }

    @ProxyMethod("enforceCallingUidAndPid")
    public static class EnforceCallingUidAndPid extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return method.invoke(who, args);
        }
    }
}
"""
    write(path, replacement)


def patch_content_provider_stub_identity() -> None:
    path = BASE / "fake/service/context/providers/ContentProviderStub.java"
    content = read(path)
    content = replace_once(
        content,
        "    private String mAppPkg;\n",
        "    private String mAppPkg;\n    private boolean mVirtualProvider;\n",
        "Track virtual versus host ContentProvider identity",
    )
    old_wrapper = """    public IInterface wrapper(final IInterface contentProviderProxy, final String appPkg) {
        mBase = contentProviderProxy;
        mAppPkg = appPkg;
        injectHook();
        return (IInterface) getProxyInvocation();
    }
"""
    new_wrapper = """    public IInterface wrapper(final IInterface contentProviderProxy, final String appPkg) {
        return wrapper(contentProviderProxy, appPkg, false);
    }

    public IInterface wrapper(
            final IInterface contentProviderProxy, final String appPkg, final boolean virtualProvider) {
        mBase = contentProviderProxy;
        mAppPkg = appPkg;
        mVirtualProvider = virtualProvider;
        injectHook();
        return (IInterface) getProxyInvocation();
    }
"""
    content = replace_once(content, old_wrapper, new_wrapper, "Add provider-kind wrapper overload")
    old_normalizer = "AttributionSourceUtils.fixAttributionSourceInArgs(args);"
    if content.count(old_normalizer) != 2:
        raise RuntimeError("Expected two provider-aware AttributionSource normalization calls")
    content = content.replace(
        old_normalizer,
        "AttributionSourceUtils.fixAttributionSourceInArgs(args, mVirtualProvider);",
    )

    start_marker = "    private void fixAttributionSourceUid(Object attributionSource) {"
    end_marker = "\n    @Override\n    public boolean isBadEnv()"
    start = content.find(start_marker)
    end = content.find(end_marker, start)
    if start < 0 or end < 0:
        raise RuntimeError("Could not locate legacy ContentProviderStub UID mutator")
    content = content[:start] + content[end:]
    if "mVirtualProvider" not in content or "setAccessible(true)" in content:
        raise RuntimeError("Legacy per-provider UID field mutation remains")
    write(path, content)


def patch_content_provider_identity_routing() -> None:
    path = BASE / "fake/service/IContentProviderProxy.java"
    content = read(path)
    old = "AttributionSourceUtils.fixAttributionSourceInArgs(args);"
    count = content.count(old)
    if count < 1:
        raise RuntimeError("Expected the generic IContentProvider AttributionSource hooks")
    content = content.replace(
        old,
        "// Identity normalization is handled by ContentProviderStub with destination context.",
    )
    content = content.replace("import top.niunaijun.blackbox.utils.AttributionSourceUtils;\n", "")
    write(path, content)

    delegate_path = BASE / "fake/delegate/ContentProviderDelegate.java"
    delegate = read(delegate_path)
    if "import top.niunaijun.blackbox.app.BActivityThread;\n" not in delegate:
        delegate = replace_once(
            delegate,
            "import top.niunaijun.blackbox.BlackBoxCore;\n",
            "import top.niunaijun.blackbox.BlackBoxCore;\n"
            "import top.niunaijun.blackbox.app.BActivityThread;\n"
            "import android.content.pm.ProviderInfo;\n",
            "Import provider ownership metadata",
        )
    delegate = replace_once(
        delegate,
        "bContentProvider = new ContentProviderStub().wrapper(iInterface, BlackBoxCore.getHostPkg());",
        "bContentProvider = new ContentProviderStub().wrapper(iInterface, BlackBoxCore.getHostPkg(), false);",
        "Mark real/external ContentProvider wrappers as host identity",
    )
    delegate = replace_once(
        delegate,
        "BRActivityThreadProviderClientRecordP.get(value)._set_mProvider(new ContentProviderStub().wrapper(iInterface, BlackBoxCore.getHostPkg()));",
        "BRActivityThreadProviderClientRecordP.get(value)._set_mProvider("
        "new ContentProviderStub().wrapper(iInterface, getProviderPackageName(providerName), isVirtualProvider(providerName)));",
        "Classify providers discovered in ActivityThread provider map",
    )
    helper_marker = "    public static void clearSettingProvider() {"
    helpers = """    private static String getCallerPackageName() {
        String packageName = BActivityThread.getAppPackageName();
        return packageName == null ? BlackBoxCore.getHostPkg() : packageName;
    }

    private static boolean isVirtualProvider(String authority) {
        if (authority == null) return false;
        ProviderInfo providerInfo = BlackBoxCore.getBPackageManager().resolveContentProvider(
                authority, 0, BActivityThread.getUserId());
        return providerInfo != null;
    }

    private static String getProviderPackageName(String authority) {
        return isVirtualProvider(authority)
                ? getCallerPackageName()
                : BlackBoxCore.getHostPkg();
    }

"""
    if helper_marker not in delegate:
        raise RuntimeError("Could not locate ContentProviderDelegate helper insertion point")
    delegate = replace_once(delegate, helper_marker, helpers + helper_marker,
            "Add provider identity classification")
    write(delegate_path, delegate)

    activity_path = BASE / "fake/service/IActivityManagerProxy.java"
    activity = read(activity_path)
    old_null = """                    if (providerInfo == null) {
                        
                        return null;
                    }"""
    new_null = """                    if (providerInfo == null) {
                        if (isGoogleProviderAuthority((String) auth)) {
                            // Fall back to an installed real/system provider only when
                            // no provider for this authority exists in the virtual package index.
                            args[getUserIndex()] = BlackBoxCore.getHostUserId();
                            content = method.invoke(who, args);
                            if (content != null) {
                                ContentProviderDelegate.update(content, (String) auth);
                            }
                            return content;
                        }
                        return null;
                    }"""
    activity = replace_once(activity, old_null, new_null,
            "Fall back to real Google provider only when no virtual provider exists")
    old_wrapper = """                    content = method.invoke(who, args);
                    Reflector.with(content).field("info").set(providerInfo);
                    Reflector.with(content)
                            .field("provider")
                            .set(
                                    new ContentProviderStub()
                                            .wrapper(
                                                    BRContentProviderNative.get().asInterface(providerBinder),
                                                    providerInfo.packageName));"""
    new_wrapper = """                    content = method.invoke(who, args);
                    Reflector.with(content).field("info").set(providerInfo);
                    String callerPackage = BActivityThread.getAppPackageName();
                    if (callerPackage == null) callerPackage = BlackBoxCore.getHostPkg();
                    Reflector.with(content)
                            .field("provider")
                            .set(
                                    new ContentProviderStub()
                                            .wrapper(
                                                    BRContentProviderNative.get().asInterface(providerBinder),
                                                    callerPackage,
                                                    true));"""
    activity = replace_once(activity, old_wrapper, new_wrapper,
            "Mark the virtual package-manager provider as virtual")
    helper_marker = "        protected int getAuthIndex() {"
    helper = """        private boolean isGoogleProviderAuthority(String authority) {
            return authority != null && (
                    authority.equals("com.google.settings")
                    || authority.equals("com.android.vending")
                    || authority.startsWith("com.android.vending.")
                    || authority.equals("com.google.android.gms")
                    || authority.startsWith("com.google.android.gms.")
                    || authority.equals("com.google.android.gsf")
                    || authority.startsWith("com.google.android.gsf.")
                    || authority.equals("com.google.android.chimera"));
        }

"""
    activity = replace_once(activity, helper_marker, helper + helper_marker,
            "Add Google provider authority fallback classifier")
    write(activity_path, activity)


def patch_legacy_binder_shims() -> None:
    hook_path = BASE / "fake/hook/HookManager.java"
    hooks = read(hook_path)

    # These two upstream shims are not safe to install on modern Android:
    # IXiaomiAttributionSourceProxy bypasses UID enforcement and rewrites
    # attribution identity globally; IFingerprintManagerProxy binds the
    # fingerprint service using the graphics-stats AIDL interface.
    for import_line, injector_line, label in (
        (
            "import top.niunaijun.blackbox.fake.service.IXiaomiAttributionSourceProxy;\\n",
            "        addInjector(new IXiaomiAttributionSourceProxy());\\n",
            "Disable the global Xiaomi AttributionSource bypass",
        ),
        (
            "import top.niunaijun.blackbox.fake.service.IFingerprintManagerProxy;\\n",
            "                addInjector(new IFingerprintManagerProxy());\\n",
            "Disable the mismatched legacy fingerprint Binder shim",
        ),
    ):
        hooks = replace_once(hooks, import_line, "", label + " import")
        hooks = replace_once(hooks, injector_line, "", label + " registration")

    if "new IXiaomiAttributionSourceProxy()" in hooks or "new IFingerprintManagerProxy()" in hooks:
        raise RuntimeError("An unsafe legacy Binder shim remains registered")
    write(hook_path, hooks)

    xiaomi_path = BASE / "fake/service/IXiaomiAttributionSourceProxy.java"
    xiaomi = read(xiaomi_path)
    if "createSafeAttributionSource()" not in xiaomi or "fixAttributionSourceUid(" not in xiaomi:
        raise RuntimeError("Unexpected upstream Xiaomi AttributionSource shim source")
    xiaomi_stub = """package top.niunaijun.blackbox.fake.service;

import top.niunaijun.blackbox.fake.hook.ClassInvocationStub;

/**
 * Disabled upstream compatibility shim.
 *
 * The original implementation globally rewrote AttributionSource objects and
 * bypassed enforceCallingUid/enforceCallingUidAndPid. Provider-aware identity
 * handling is implemented by AttributionSourceUtils and ContentProviderStub.
 */
public final class IXiaomiAttributionSourceProxy extends ClassInvocationStub {
    public IXiaomiAttributionSourceProxy() {
        super();
    }

    @Override
    protected Object getWho() {
        return null;
    }

    @Override
    protected void inject(Object base, Object proxy) {
        // Intentionally disabled.
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }
}
"""
    write(xiaomi_path, xiaomi_stub)

    fingerprint_path = BASE / "fake/service/IFingerprintManagerProxy.java"
    fingerprint = read(fingerprint_path)
    old_constant = "Context.FINGERPRINT_SERVICE"
    if fingerprint.count(old_constant) != 3:
        raise RuntimeError("Fingerprint service shim no longer has the reviewed three constant references")
    fingerprint = fingerprint.replace(old_constant, '"fingerprint"')
    write(fingerprint_path, fingerprint)


def patch_google_system_account_manager_bridge() -> None:
    path = BASE / "fake/service/IAccountManagerProxy.java"
    content = read(path)
    expected = """    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        Slog.d(TAG, "call " + method.getName());
        return super.invoke(proxy, method, args);
    }
"""
    if expected not in content:
        raise RuntimeError("IAccountManagerProxy is not using the native virtual BAccountManager handlers")
    forbidden = (
        "shouldUseSystemAccountManager",
        "Forwarding Google AccountManager call to Android system service",
        "AccountManager route package=",
    )
    if any(fragment in content for fragment in forbidden):
        raise RuntimeError("A system AccountManager bridge would split virtual Google accounts")
    # Keep upstream per-method hooks: they all dispatch to BAccountManagerService.
    if '@ProxyMethod("getAccounts")' not in content:
        get_accounts_hook = """    @ProxyMethod("getAccounts")
    public static class getAccounts extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BAccountManager.get().getAccountsAsUser((String) args[0]);
        }
    }

"""
        marker = '    @ProxyMethod("getAccountsForPackage")'
        content = replace_once(
            content, marker, get_accounts_hook + marker,
            "Route IAccountManager.getAccounts through the virtual account service",
        )
    required_hooks = (
        '@ProxyMethod("getAccounts")',
        '@ProxyMethod("getAccountsAsUser")',
        '@ProxyMethod("getAccountsByTypeForPackage")',
        '@ProxyMethod("getAuthenticatorTypes")',
        '@ProxyMethod("addAccount")',
        '@ProxyMethod("registerAccountListener")',
    )
    if any(hook not in content for hook in required_hooks):
        raise RuntimeError("A required virtual AccountManager hook is missing")
    write(path, content)


def patch_virtual_account_get_all() -> None:
    path = BASE / "core/system/accounts/BAccountManagerService.java"
    content = read(path)
    start_marker = "    public Account[] getAccountsAsUser(String accountType, int userId) throws RemoteException {"
    end_marker = "\n    @Override"
    start = content.find(start_marker)
    end = content.find(end_marker, start)
    if start < 0 or end < 0:
        raise RuntimeError("Could not locate BAccountManagerService.getAccountsAsUser")
    method = content[start:end]
    old = "                if (account.account.type.equals(accountType)) {"
    new = "                if (accountType == null || account.account.type.equals(accountType)) {"
    if method.count(old) != 1:
        raise RuntimeError("getAccountsAsUser no longer has the reviewed account-type filter")
    method = method.replace(old, new)
    content = content[:start] + method + content[end:]
    write(path, content)


def patch_install_component_index_refresh() -> None:
    path = BASE / "core/system/pm/BPackageManagerService.java"
    content = read(path)
    old = """            mComponentResolver.removeAllComponents(bPackageSettings.pkg);
            mComponentResolver.addAllComponents(bPackageSettings.pkg);
            mSettings.scanPackage(aPackage.packageName);
            onPackageInstalled(bPackageSettings.pkg.packageName, userId);"""
    new = """            // scanPackage() can replace BPackageSettings.pkg after a system
            // package update/reInstallBySystem(). Rebuild the resolver from the
            // object currently stored in mPackages, not the pre-scan instance.
            mSettings.scanPackage(aPackage.packageName);
            synchronized (mPackages) {
                BPackageSettings installedSettings = mPackages.get(aPackage.packageName);
                if (installedSettings == null || installedSettings.pkg == null) {
                    throw new IllegalStateException(
                            "Package settings disappeared after scan: " + aPackage.packageName);
                }
                if (bPackageSettings.pkg != null) {
                    mComponentResolver.removeAllComponents(bPackageSettings.pkg);
                }
                if (installedSettings.pkg != bPackageSettings.pkg) {
                    mComponentResolver.removeAllComponents(installedSettings.pkg);
                }
                mComponentResolver.addAllComponents(installedSettings.pkg);
            }
            onPackageInstalled(aPackage.packageName, userId);"""
    content = replace_once(content, old, new,
            "Rebuild component resolver after Settings scan/reinstall")
    write(path, content)


def patch_android16_hidden_api_bypass_bootstrap() -> None:
    path = BASE / "BlackBoxCore.java"
    content = read(path)
    old = """        if(!NativeCore.disableHiddenApi()){
            try {
                Reflection.unseal(context);
            } catch (Throwable t) {
                Slog.w(TAG, "Reflection.unseal failed: " + t.getMessage());
            }
        }"""
    new = """        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P) {
            if (!NativeCore.disableHiddenApi()) {
                try {
                    Reflection.unseal(context);
                } catch (Throwable t) {
                    Slog.w(TAG, "Reflection.unseal failed: " + t.getMessage());
                }
            }
        } else {
            // Clone Studio invokes LSPosed HiddenApiBypass in the host
            // Application attachBaseContext in every process. Avoid the obsolete
            // libart symbol lookup on Android 9 and newer.
            Slog.i(TAG, "Skipping legacy native Hidden API bypass after application bootstrap");
        }"""
    content = replace_once(content, old, new,
            "Skip legacy native Hidden API bypass on Android P and newer")
    write(path, content)


def patch_broadcast_user_routing() -> None:
    path = BASE / "fake/service/IActivityManagerProxy.java"
    content = read(path)
    class_marker = "    public static class BroadcastIntent extends MethodHook {"
    hook_marker = "        protected Object hook(Object who, Method method, Object[] args) throws Throwable {"
    helper_marker = "        int getIntentIndex(Object[] args) {"
    class_start = content.find(class_marker)
    hook_start = content.find(hook_marker, class_start)
    helper_start = content.find(helper_marker, hook_start)
    if class_start < 0 or hook_start < 0 or helper_start < 0:
        raise RuntimeError("Could not locate the BroadcastIntent hook body")

    old_loader = "proxyIntent.setExtrasClassLoader(BActivityThread.getApplication().getClassLoader());"
    new_loader = "proxyIntent.setExtrasClassLoader(getBroadcastExtrasClassLoader());"
    content = replace_once(content, old_loader, new_loader,
            "Avoid dereferencing Application before bindApplication completes")

    host_user_routing = """            // Virtual broadcasts were already routed to the requested BlackBox
            // profile above. The host Binder call must use the real Android
            // host user; forwarding USER_ALL (-1) from an app UID causes
            // INTERACT_ACROSS_USERS SecurityException on Android 16.
            int userIndex = args.length - 1;
            if (userIndex >= 0 && args[userIndex] instanceof Integer) {
                args[userIndex] = BlackBoxCore.getHostUserId();
            }

"""
    if "Virtual broadcasts were already routed" not in content:
        loop_marker = "            for (int i = 0; i < args.length; i++) {"
        loop_start = content.find(loop_marker, hook_start)
        if loop_start < 0 or loop_start >= helper_start:
            raise RuntimeError("Could not locate BroadcastIntent host-user routing point")
        content = content[:loop_start] + host_user_routing + content[loop_start:]

    helper_marker = "        int getIntentIndex(Object[] args) {"
    classloader_helper = """        private ClassLoader getBroadcastExtrasClassLoader() {
            android.app.Application application = BActivityThread.getApplication();
            if (application != null) {
                ClassLoader appClassLoader = application.getClassLoader();
                if (appClassLoader != null) return appClassLoader;
            }

            // handleBindApplication can call sendBroadcast from Application.attachBaseContext.
            // In that interval, the LoadedApk is already available while Application is null.
            try {
                Object loadedApk = BActivityThread.currentActivityThread().getPackageInfo();
                if (loadedApk != null) {
                    Method getter = loadedApk.getClass().getMethod("getClassLoader");
                    Object value = getter.invoke(loadedApk);
                    if (value instanceof ClassLoader) return (ClassLoader) value;
                }
            } catch (Throwable error) {
                Slog.w(TAG, "LoadedApk classloader is not available during early broadcast", error);
            }

            ClassLoader threadClassLoader = Thread.currentThread().getContextClassLoader();
            if (threadClassLoader != null) return threadClassLoader;

            ClassLoader hostClassLoader = BlackBoxCore.getContext().getClassLoader();
            return hostClassLoader != null ? hostClassLoader : ClassLoader.getSystemClassLoader();
        }

"""
    if "getBroadcastExtrasClassLoader()" not in content:
        raise RuntimeError("BroadcastIntent classloader replacement was not applied")
    if "private ClassLoader getBroadcastExtrasClassLoader()" not in content:
        content = replace_once(content, helper_marker, classloader_helper + helper_marker,
                "Add early-bind-safe broadcast classloader fallback")
    write(path, content)




def patch_agp9_bcore_aidl_list() -> None:
    path = Path("vendor/MaxCloner/Bcore/build.gradle")
    content = read(path)
    entries = (
        "android/app/IServiceConnection.aidl",
        "android/accounts/IAccountManagerResponse.aidl",
    )
    for entry in entries:
        old = '    aidlPackagedList "' + entry + '"'
        new = '    aidlPackagedList.add("' + entry + '")'
        content = replace_once(
            content, old, new,
            "Migrate Bcore AIDL packaged-list declaration for AGP 9",
        )
    if 'aidlPackagedList "' in content:
        raise RuntimeError("Legacy aidlPackagedList method calls remain in Bcore")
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
        patch_legacy_binder_shims()
        patch_google_system_account_manager_bridge()
        patch_virtual_account_get_all()
        patch_install_component_index_refresh()
        patch_android16_hidden_api_bypass_bootstrap()
        patch_broadcast_user_routing()
        patch_agp9_bcore_aidl_list()
        print(
            "Applied Anti-Pain engine fixes: safe launch-intent resolution, "
            "virtual Google providers and authentic package metadata, declared "
            "Application fallback with a valid base context, virtual account "
            "authenticator binding, provider-aware Android 16 AttributionSource identity, "
            "virtual-only Google accounts, strict provider process ownership, "
            "post-install component resolver refresh, early hidden-API bootstrap, "
            "safe early-broadcast classloader fallback, host-user broadcast routing, "
            "transparent GMS calls, and complete "
            "split/native-library import."
        )
        return 0
    except Exception as error:
        print(f"Engine patch failed safely: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
