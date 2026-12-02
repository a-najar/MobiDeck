#!/usr/bin/env python3
"""Generates MobiDeckCamera.xcodeproj (project.pbxproj + shared scheme).

No third-party tools: run `python3 generate_project.py` after adding/removing source files.
Object IDs are derived from stable names, so regenerating produces an identical file.
"""
import hashlib
import os

ROOT = os.path.dirname(os.path.abspath(__file__))
PROJECT = "MobiDeckCamera"
TEAM = "9647KTC422"
DEPLOYMENT_TARGET = "13.0"

APP_BUNDLE_ID = "dev.youdroid.mobideck.camera"
EXT_BUNDLE_ID = "dev.youdroid.mobideck.camera.extension"

APP_SOURCES = ["MobiDeckCamera/MobiDeckCameraApp.swift", "MobiDeckCamera/ContentView.swift",
               "MobiDeckCamera/ExtensionManager.swift"]
EXT_SOURCES = ["CameraExtension/main.swift", "CameraExtension/CameraProvider.swift"]
SHARED_SOURCES = ["Shared/WireProtocol.swift", "Shared/FrameGeometry.swift", "Shared/FrameRenderer.swift",
                  "Shared/CameraServer.swift"]
TEST_SOURCES = ["Tests/WireProtocolTests.swift", "Tests/FrameGeometryTests.swift",
                "Tests/FrameRendererTests.swift", "Tests/CameraServerTests.swift"]
OTHER_FILES = ["MobiDeckCamera/Info.plist", "MobiDeckCamera/MobiDeckCamera.entitlements",
               "CameraExtension/Info.plist", "CameraExtension/CameraExtension.entitlements",
               "tools/test-client.swift"]


def oid(*parts):
    return hashlib.md5("/".join(parts).encode()).hexdigest()[:24].upper()


def q(value):
    """Quote a pbxproj string when needed."""
    if value and all(c.isalnum() or c in "._/" for c in value) and not value.startswith("_"):
        return value
    return '"' + value.replace("\\", "\\\\").replace('"', '\\"') + '"'


def fmt(value, indent):
    pad = "\t" * indent
    if isinstance(value, dict):
        lines = ["{"]
        for k, v in value.items():
            lines.append(f"{pad}\t{q(k)} = {fmt(v, indent + 1)};")
        lines.append(pad + "}")
        return "\n".join(lines)
    if isinstance(value, list):
        lines = ["("]
        for v in value:
            lines.append(f"{pad}\t{fmt(v, indent + 1)},")
        lines.append(pad + ")")
        return "\n".join(lines)
    return q(str(value))


objects = {}


def add(object_id, isa, **fields):
    objects[object_id] = dict(isa=isa, **fields)
    return object_id


def file_type(path):
    ext = os.path.splitext(path)[1]
    return {".swift": "sourcecode.swift", ".plist": "text.plist.xml",
            ".entitlements": "text.plist.entitlements"}.get(ext, "text")


# --- File references & groups -------------------------------------------------
all_files = APP_SOURCES + EXT_SOURCES + SHARED_SOURCES + TEST_SOURCES + OTHER_FILES
file_refs = {}
for path in all_files:
    file_refs[path] = add(oid("fileref", path), "PBXFileReference", lastKnownFileType=file_type(path),
                          path=os.path.basename(path), sourceTree="<group>")

groups = {}
for path in all_files:
    folder = os.path.dirname(path)
    groups.setdefault(folder, []).append(file_refs[path])

group_ids = {}
for folder in ["MobiDeckCamera", "CameraExtension", "Shared", "Tests", "tools"]:
    group_ids[folder] = add(oid("group", folder), "PBXGroup", children=groups[folder], path=folder,
                            sourceTree="<group>")

APP_PRODUCT = add(oid("product", "app"), "PBXFileReference", explicitFileType="wrapper.application",
                  includeInIndex="0", path="MobiDeck Camera.app", sourceTree="BUILT_PRODUCTS_DIR")
EXT_PRODUCT = add(oid("product", "ext"), "PBXFileReference", explicitFileType="wrapper.system-extension",
                  includeInIndex="0", path=f"{EXT_BUNDLE_ID}.systemextension", sourceTree="BUILT_PRODUCTS_DIR")
TEST_PRODUCT = add(oid("product", "tests"), "PBXFileReference", explicitFileType="wrapper.cfbundle",
                   includeInIndex="0", path="CameraCoreTests.xctest", sourceTree="BUILT_PRODUCTS_DIR")
products_group = add(oid("group", "Products"), "PBXGroup", children=[APP_PRODUCT, EXT_PRODUCT, TEST_PRODUCT],
                     name="Products", sourceTree="<group>")
main_group = add(oid("group", "main"), "PBXGroup",
                 children=[group_ids[f] for f in ["MobiDeckCamera", "CameraExtension", "Shared", "Tests", "tools"]]
                 + [products_group], sourceTree="<group>")


# --- Build phases -------------------------------------------------------------
def sources_phase(target, paths):
    files = [add(oid("buildfile", target, p), "PBXBuildFile", fileRef=file_refs[p]) for p in paths]
    return add(oid("phase", target, "sources"), "PBXSourcesBuildPhase", buildActionMask="2147483647",
               files=files, runOnlyForDeploymentPostprocessing="0")


def empty_phase(target, isa, name):
    return add(oid("phase", target, name), isa, buildActionMask="2147483647", files=[],
               runOnlyForDeploymentPostprocessing="0")


embed_ext = add(oid("buildfile", "app", "embed-ext"), "PBXBuildFile", fileRef=EXT_PRODUCT,
                settings={"ATTRIBUTES": ["RemoveHeadersOnCopy"]})
embed_phase = add(oid("phase", "app", "embed"), "PBXCopyFilesBuildPhase", buildActionMask="2147483647",
                  dstPath="$(SYSTEM_EXTENSIONS_FOLDER_PATH)", dstSubfolderSpec="16", files=[embed_ext],
                  name="Embed System Extensions", runOnlyForDeploymentPostprocessing="0")


# --- Build configurations -----------------------------------------------------
def config_list(owner, debug, release):
    d = add(oid("config", owner, "Debug"), "XCBuildConfiguration", buildSettings=debug, name="Debug")
    r = add(oid("config", owner, "Release"), "XCBuildConfiguration", buildSettings=release, name="Release")
    return add(oid("configlist", owner), "XCConfigurationList", buildConfigurations=[d, r],
               defaultConfigurationIsVisible="0", defaultConfigurationName="Release")


project_common = {
    "ALWAYS_SEARCH_USER_PATHS": "NO",
    "CLANG_ENABLE_MODULES": "YES",
    "CLANG_ENABLE_OBJC_ARC": "YES",
    "CODE_SIGN_IDENTITY": "Apple Development",
    "CODE_SIGN_STYLE": "Automatic",
    "COPY_PHASE_STRIP": "NO",
    "CURRENT_PROJECT_VERSION": "1",
    "DEVELOPMENT_TEAM": TEAM,
    "ENABLE_HARDENED_RUNTIME": "YES",
    "ENABLE_STRICT_OBJC_MSGSEND": "YES",
    "GCC_NO_COMMON_BLOCKS": "YES",
    "MACOSX_DEPLOYMENT_TARGET": DEPLOYMENT_TARGET,
    "MARKETING_VERSION": "1.0",
    "SDKROOT": "macosx",
    "SWIFT_VERSION": "5.0",
}
project_debug = dict(project_common, **{
    "DEBUG_INFORMATION_FORMAT": "dwarf",
    "ENABLE_TESTABILITY": "YES",
    "GCC_OPTIMIZATION_LEVEL": "0",
    "ONLY_ACTIVE_ARCH": "YES",
    "SWIFT_ACTIVE_COMPILATION_CONDITIONS": "DEBUG",
    "SWIFT_OPTIMIZATION_LEVEL": "-Onone",
})
project_release = dict(project_common, **{
    "DEBUG_INFORMATION_FORMAT": "dwarf-with-dsym",
    "SWIFT_COMPILATION_MODE": "wholemodule",
    "SWIFT_OPTIMIZATION_LEVEL": "-O",
})

app_settings = {
    "ASSETCATALOG_COMPILER_APPICON_NAME": "",
    "CODE_SIGN_ENTITLEMENTS": "MobiDeckCamera/MobiDeckCamera.entitlements",
    "ENABLE_APP_SANDBOX": "YES",
    "INFOPLIST_FILE": "MobiDeckCamera/Info.plist",
    "LD_RUNPATH_SEARCH_PATHS": ["$(inherited)", "@executable_path/../Frameworks"],
    "PRODUCT_BUNDLE_IDENTIFIER": APP_BUNDLE_ID,
    "PRODUCT_MODULE_NAME": "MobiDeckCamera",
    "PRODUCT_NAME": "MobiDeck Camera",
    "REGISTER_APP_GROUPS": "YES",
}
ext_settings = {
    "CODE_SIGN_ENTITLEMENTS": "CameraExtension/CameraExtension.entitlements",
    "ENABLE_APP_SANDBOX": "YES",
    "INFOPLIST_FILE": "CameraExtension/Info.plist",
    "LD_RUNPATH_SEARCH_PATHS": ["$(inherited)", "@executable_path/../Frameworks",
                                "@executable_path/../../../../Frameworks"],
    "PRODUCT_BUNDLE_IDENTIFIER": EXT_BUNDLE_ID,
    "PRODUCT_MODULE_NAME": "MobiDeckCameraExtension",
    "PRODUCT_NAME": "$(PRODUCT_BUNDLE_IDENTIFIER)",
    "REGISTER_APP_GROUPS": "YES",
    "SKIP_INSTALL": "YES",
}
test_settings = {
    "GENERATE_INFOPLIST_FILE": "YES",
    "PRODUCT_BUNDLE_IDENTIFIER": "dev.youdroid.mobideck.camera.tests",
    "PRODUCT_NAME": "CameraCoreTests",
    "MACOSX_DEPLOYMENT_TARGET": "14.0",
    "CODE_SIGN_IDENTITY": "Apple Development",
}


# --- Targets ------------------------------------------------------------------
def native_target(key, name, product, product_type, phases, settings, dependencies=()):
    return add(oid("target", key), "PBXNativeTarget",
               buildConfigurationList=config_list(key, settings, settings), buildPhases=phases,
               buildRules=[], dependencies=list(dependencies), name=name, productName=name,
               productReference=product, productType=product_type)


ext_target = native_target(
    "ext", "MobiDeckCameraExtension", EXT_PRODUCT, "com.apple.product-type.system-extension",
    [sources_phase("ext", EXT_SOURCES + SHARED_SOURCES),
     empty_phase("ext", "PBXFrameworksBuildPhase", "frameworks"),
     empty_phase("ext", "PBXResourcesBuildPhase", "resources")],
    ext_settings)

proxy = add(oid("proxy", "app-ext"), "PBXContainerItemProxy", containerPortal=oid("project"), proxyType="1",
            remoteGlobalIDString=ext_target, remoteInfo="MobiDeckCameraExtension")
dependency = add(oid("dependency", "app-ext"), "PBXTargetDependency", target=ext_target, targetProxy=proxy)

app_target = native_target(
    "app", "MobiDeckCamera", APP_PRODUCT, "com.apple.product-type.application",
    [sources_phase("app", APP_SOURCES),
     empty_phase("app", "PBXFrameworksBuildPhase", "frameworks"),
     empty_phase("app", "PBXResourcesBuildPhase", "resources"),
     embed_phase],
    app_settings, [dependency])

test_target = native_target(
    "tests", "CameraCoreTests", TEST_PRODUCT, "com.apple.product-type.bundle.unit-test",
    [sources_phase("tests", TEST_SOURCES + SHARED_SOURCES),
     empty_phase("tests", "PBXFrameworksBuildPhase", "frameworks")],
    test_settings)

add(oid("project"), "PBXProject",
    attributes={"BuildIndependentTargetsInParallel": "1", "LastSwiftUpdateCheck": "2700",
                "LastUpgradeCheck": "2700"},
    buildConfigurationList=config_list("project", project_debug, project_release),
    compatibilityVersion="Xcode 14.0", developmentRegion="en", hasScannedForEncodings="0",
    knownRegions=["en", "Base"], mainGroup=main_group, productRefGroup=products_group, projectDirPath="",
    projectRoot="", targets=[app_target, ext_target, test_target])


# --- Write --------------------------------------------------------------------
def render():
    out = ["// !$*UTF8*$!", "{", "\tarchiveVersion = 1;", "\tclasses = {", "\t};", "\tobjectVersion = 56;",
           "\tobjects = {"]
    by_isa = {}
    for object_id, obj in objects.items():
        by_isa.setdefault(obj["isa"], []).append((object_id, obj))
    for isa in sorted(by_isa):
        out.append(f"\n/* Begin {isa} section */")
        for object_id, obj in sorted(by_isa[isa]):
            fields = {"isa": obj["isa"], **{k: v for k, v in obj.items() if k != "isa"}}
            out.append(f"\t\t{object_id} = {fmt(fields, 2)};")
        out.append(f"/* End {isa} section */")
    out += ["\t};", f"\trootObject = {oid('project')};", "}", ""]
    return "\n".join(out)


def test_scheme():
    """Test-only scheme: builds just CameraCoreTests (no app, no extension, no provisioning needed)."""
    ref = (f'<BuildableReference BuildableIdentifier = "primary" BlueprintIdentifier = "{test_target}" '
           f'BuildableName = "CameraCoreTests.xctest" BlueprintName = "CameraCoreTests" '
           f'ReferencedContainer = "container:{PROJECT}.xcodeproj"></BuildableReference>')
    return f'''<?xml version="1.0" encoding="UTF-8"?>
<Scheme LastUpgradeVersion = "2700" version = "1.7">
   <BuildAction parallelizeBuildables = "YES" buildImplicitDependencies = "YES">
      <BuildActionEntries>
         <BuildActionEntry buildForTesting = "YES" buildForRunning = "NO" buildForProfiling = "NO" buildForArchiving = "NO" buildForAnalyzing = "YES">
            {ref}
         </BuildActionEntry>
      </BuildActionEntries>
   </BuildAction>
   <TestAction buildConfiguration = "Debug" selectedDebuggerIdentifier = "Xcode.DebuggerFoundation.Debugger.LLDB" selectedLauncherIdentifier = "Xcode.DebuggerFoundation.Launcher.LLDB" shouldUseLaunchSchemeArgsEnv = "YES">
      <Testables>
         <TestableReference skipped = "NO">
            {ref}
         </TestableReference>
      </Testables>
   </TestAction>
   <LaunchAction buildConfiguration = "Debug" launchStyle = "0" useCustomWorkingDirectory = "NO" ignoresPersistentStateOnLaunch = "NO" debugDocumentVersioning = "YES" debugServiceExtension = "internal" allowLocationSimulation = "YES"></LaunchAction>
   <ProfileAction buildConfiguration = "Release" shouldUseLaunchSchemeArgsEnv = "YES" savedToolIdentifier = "" useCustomWorkingDirectory = "NO" debugDocumentVersioning = "YES"></ProfileAction>
   <AnalyzeAction buildConfiguration = "Debug"></AnalyzeAction>
   <ArchiveAction buildConfiguration = "Release" revealArchiveInOrganizer = "YES"></ArchiveAction>
</Scheme>
'''


def scheme():
    def ref(target, buildable, name):
        return (f'<BuildableReference BuildableIdentifier = "primary" BlueprintIdentifier = "{target}" '
                f'BuildableName = "{buildable}" BlueprintName = "{name}" '
                f'ReferencedContainer = "container:{PROJECT}.xcodeproj"></BuildableReference>')
    app_ref = ref(app_target, "MobiDeck Camera.app", "MobiDeckCamera")
    test_ref = ref(test_target, "CameraCoreTests.xctest", "CameraCoreTests")
    return f'''<?xml version="1.0" encoding="UTF-8"?>
<Scheme LastUpgradeVersion = "2700" version = "1.7">
   <BuildAction parallelizeBuildables = "YES" buildImplicitDependencies = "YES">
      <BuildActionEntries>
         <BuildActionEntry buildForTesting = "YES" buildForRunning = "YES" buildForProfiling = "YES" buildForArchiving = "YES" buildForAnalyzing = "YES">
            {app_ref}
         </BuildActionEntry>
      </BuildActionEntries>
   </BuildAction>
   <TestAction buildConfiguration = "Debug" selectedDebuggerIdentifier = "Xcode.DebuggerFoundation.Debugger.LLDB" selectedLauncherIdentifier = "Xcode.DebuggerFoundation.Launcher.LLDB" shouldUseLaunchSchemeArgsEnv = "YES">
      <Testables>
         <TestableReference skipped = "NO">
            {test_ref}
         </TestableReference>
      </Testables>
   </TestAction>
   <LaunchAction buildConfiguration = "Debug" selectedDebuggerIdentifier = "Xcode.DebuggerFoundation.Debugger.LLDB" selectedLauncherIdentifier = "Xcode.DebuggerFoundation.Launcher.LLDB" launchStyle = "0" useCustomWorkingDirectory = "NO" ignoresPersistentStateOnLaunch = "NO" debugDocumentVersioning = "YES" debugServiceExtension = "internal" allowLocationSimulation = "YES">
      <BuildableProductRunnable runnableDebuggingMode = "0">
         {app_ref}
      </BuildableProductRunnable>
   </LaunchAction>
   <ProfileAction buildConfiguration = "Release" shouldUseLaunchSchemeArgsEnv = "YES" savedToolIdentifier = "" useCustomWorkingDirectory = "NO" debugDocumentVersioning = "YES">
      <BuildableProductRunnable runnableDebuggingMode = "0">
         {app_ref}
      </BuildableProductRunnable>
   </ProfileAction>
   <AnalyzeAction buildConfiguration = "Debug"></AnalyzeAction>
   <ArchiveAction buildConfiguration = "Release" revealArchiveInOrganizer = "YES"></ArchiveAction>
</Scheme>
'''


if __name__ == "__main__":
    proj_dir = os.path.join(ROOT, f"{PROJECT}.xcodeproj")
    scheme_dir = os.path.join(proj_dir, "xcshareddata", "xcschemes")
    os.makedirs(scheme_dir, exist_ok=True)
    with open(os.path.join(proj_dir, "project.pbxproj"), "w") as f:
        f.write(render())
    with open(os.path.join(scheme_dir, "MobiDeckCamera.xcscheme"), "w") as f:
        f.write(scheme())
    with open(os.path.join(scheme_dir, "CameraCoreTests.xcscheme"), "w") as f:
        f.write(test_scheme())
    print(f"wrote {proj_dir}")
