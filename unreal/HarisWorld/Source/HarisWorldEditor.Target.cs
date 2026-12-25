using UnrealBuildTool;

public class HarisWorldEditorTarget : TargetRules
{
	public HarisWorldEditorTarget(TargetInfo Target) : base(Target)
	{
		Type = TargetType.Editor;
		DefaultBuildSettings = BuildSettingsVersion.Latest;
		IncludeOrderVersion = EngineIncludeOrderVersion.Latest;
		ExtraModuleNames.Add("HarisWorld");
	}
}
