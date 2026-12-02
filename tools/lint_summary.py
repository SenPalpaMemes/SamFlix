"""Prints Android lint's findings: every error, and warnings that matter on TVs and older
Android (API use, performance, threading), grouped by check."""
import sys, collections, xml.etree.ElementTree as ET

path = sys.argv[1]
try:
    issues = ET.parse(path).getroot().findall("issue")
except Exception as e:
    print(f"no lint report ({e})"); sys.exit(0)
KEEP = {"NewApi", "InlinedApi", "WrongThread", "StaticFieldLeak", "Recycle", "UnsafeOptInUsageError",
        "DrawAllocation", "ObsoleteSdkInt", "UnspecifiedRegisterReceiverFlag", "MissingPermission",
        "Leanback", "MissingLeanbackLauncher", "MissingLeanbackSupport", "PermissionImpliesUnsupportedHardware",
        "ImpliedTouchscreenHardware", "ExportedReceiver", "UnspecifiedImmutableFlag", "AutoboxingStateCreation",
        "ProduceStateDoesNotAssignValue", "ComposableNaming", "CoroutineCreationDuringComposition", "FlowOperatorInvokedInComposition",
        "UnrememberedMutableState", "UnrememberedAnimatable", "StateFlowValueCalledInComposition", "RememberReturnType",
        "ModifierFactoryUnreferencedReceiver", "UnusedMaterial3ScaffoldPaddingParameter", "ScopedStorage", "QueryAllPackagesPermission",
        "DiscouragedApi", "DefaultLocale", "SimpleDateFormat"}
groups = collections.defaultdict(list)
for i in issues:
    sev, ident = i.get("severity"), i.get("id")
    if sev in ("Error", "Fatal") or ident in KEEP:
        loc = i.find("location")
        where = f"{loc.get('file','').split('/app/src/main/')[-1]}:{loc.get('line','?')}" if loc is not None else "?"
        groups[(sev, ident)].append(f"{where}  {i.get('message','')[:160]}")
print(f"LINT: {len(issues)} findings in all; {sum(len(v) for v in groups.values())} listed below")
for (sev, ident), lines in sorted(groups.items()):
    print(f"--- {sev} {ident} ({len(lines)})")
    for l in lines[:25]:
        print("   " + l)
